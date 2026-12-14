package cloudws

import (
	"archive/tar"
	"archive/zip"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"io/fs"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"opencodex-bridge/pkg/workspace"
)

const (
	workspaceRepoPrefix = "ocx-cw-"
	workspaceMarker     = "[ocx-cloud-workspace]"
	workspaceTopic      = "opencodex-cloud-workspace"
	maxUploadFileBytes  = 2 * 1024 * 1024 // 2 MB per source file
	maxUploadFilesCount = 450
	maxExtractFileBytes = 200 * 1024 * 1024 // 200 MB per artifact (APKs/binaries)
)

var (
	githubOwnerRe = regexp.MustCompile(`^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$`)
	secretTokenRe = regexp.MustCompile(`(?:github_pat_[A-Za-z0-9_]{20,}|ghp_[A-Za-z0-9]{20,}|gho_[A-Za-z0-9]{20,}|ghs_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z\-_]{30,}|sk-[A-Za-z0-9]{20,}|sk-ant-[A-Za-z0-9\-_]{20,})`)
)

// Manager owns the authenticated GitHub Cloud Workspace lifecycle, local
// loopback ScopedProxy, push/pull/artifact downloads, and safe repo content
// cleaning (orphan commit + run cleanup while keeping the workspace connected).
type Manager struct {
	mu           sync.Mutex
	ws           *workspace.Service
	githubAPI    string // https://api.github.com (overridable in tests)
	httpClient   *http.Client
	connected    bool
	pat          string // kept strictly in memory; persisted ONLY encrypted in Android Keystore
	owner        string
	accountURL   string
	repoName     string // intentionally hidden from UI status snapshots
	workspaceID  string // 7-digit masked display ID
	visibility   string // "public" | "private"
	autoClean    bool
	proxy        *ScopedProxy
	lastSyncMs   int64
	lastCleanMs  int64
	lastBuild    string
	recentRuns   []WorkflowRunInfo
	lastError    string
}

func NewManager(ws *workspace.Service) *Manager {
	return &Manager{
		ws:         ws,
		githubAPI:  "https://api.github.com",
		httpClient: &http.Client{Timeout: 60 * time.Second},
		visibility: "public",
		autoClean:  true,
		recentRuns: []WorkflowRunInfo{},
	}
}

// NormalizeGitHubOwner accepts:
//   - "https://github.com/xxxxx"
//   - "github.com/xxxxx"
//   - "https://github.com/xxxxx/abcd" (automatically removes "/abcd"!)
//   - "github.com/xxxxx/abcd/tree/main"
//   - "xxxxx"
// and returns (owner="xxxxx", accountURL="https://github.com/xxxxx").
func NormalizeGitHubOwner(raw string) (string, string, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return "", "", nil
	}
	s = strings.TrimSuffix(s, ".git")
	if !strings.Contains(s, "://") && (strings.HasPrefix(strings.ToLower(s), "github.com/") || strings.HasPrefix(strings.ToLower(s), "www.github.com/")) {
		s = "https://" + s
	}
	var owner string
	if strings.Contains(s, "://") {
		u, err := url.Parse(s)
		if err != nil {
			return "", "", fmt.Errorf("invalid GitHub URL: %w", err)
		}
		host := strings.ToLower(u.Hostname())
		if host != "github.com" && host != "www.github.com" {
			return "", "", fmt.Errorf("expected github.com link, got host %q", host)
		}
		parts := strings.Split(strings.Trim(u.Path, "/"), "/")
		if len(parts) == 0 || strings.TrimSpace(parts[0]) == "" {
			return "", "", fmt.Errorf("missing GitHub username in URL %q", raw)
		}
		owner = strings.TrimSpace(parts[0])
	} else {
		parts := strings.Split(strings.Trim(s, "/"), "/")
		owner = strings.TrimSpace(parts[0])
	}
	owner = strings.TrimPrefix(owner, "@")
	if !githubOwnerRe.MatchString(owner) {
		return "", "", fmt.Errorf("invalid GitHub username %q", owner)
	}
	return owner, "https://github.com/" + owner, nil
}

// Connect authenticates the PAT against GitHub, validates it matches the
// normalized GitHub account link (if provided), and keeps the session ready.
func (m *Manager) Connect(ctx context.Context, req ConnectRequest) (Status, error) {
	pat := strings.TrimSpace(req.PAT)
	if pat == "" {
		return m.Status(), fmt.Errorf("GitHub Personal Access Token (PAT) is required")
	}
	expectedOwner, _, err := NormalizeGitHubOwner(req.MainURL)
	if err != nil {
		return m.Status(), err
	}

	userLogin, err := m.fetchAuthenticatedLogin(ctx, pat)
	if err != nil {
		m.mu.Lock()
		m.lastError = err.Error()
		m.mu.Unlock()
		return m.Status(), err
	}
	if expectedOwner != "" && !strings.EqualFold(expectedOwner, userLogin) {
		msg := fmt.Errorf("PAT belongs to @%s, which does not match github.com/%s", userLogin, expectedOwner)
		m.mu.Lock()
		m.lastError = msg.Error()
		m.mu.Unlock()
		return m.Status(), msg
	}

	vis := normalizeVisibility(req.Visibility)

	m.mu.Lock()
	if m.proxy != nil {
		m.proxy.Stop()
		m.proxy = nil
	}
	m.connected = true
	m.pat = pat
	m.owner = userLogin
	m.accountURL = "https://github.com/" + userLogin
	m.repoName = ""
	m.workspaceID = ""
	m.visibility = vis
	if req.AutoClean != nil {
		m.autoClean = *req.AutoClean
	}
	m.lastError = ""
	m.mu.Unlock()

	clearCloudEnvVars()
	return m.Status(), nil
}

// CreateOrFindWorkspace checks the logged-in GitHub account for an existing
// OpencodeX Cloud Workspace repo (marker `[ocx-cloud-workspace]` + prefix
// `ocx-cw-`). If found, reconnects to it; if not found (first time or deleted
// by user on GitHub), creates a new random-named repo, then launches the
// local-only random-port ScopedProxy with a custom Contents+Actions API key.
func (m *Manager) CreateOrFindWorkspace(ctx context.Context, req CreateRequest) (Status, error) {
	m.mu.Lock()
	if !m.connected || m.pat == "" || m.owner == "" {
		m.mu.Unlock()
		return m.Status(), fmt.Errorf("connect your GitHub account first")
	}
	pat := m.pat
	owner := m.owner
	vis := m.visibility
	if strings.TrimSpace(req.Visibility) != "" {
		vis = normalizeVisibility(req.Visibility)
		m.visibility = vis
	}
	if req.AutoClean != nil {
		m.autoClean = *req.AutoClean
	}
	existingRepo := m.repoName
	existingProxy := m.proxy
	m.mu.Unlock()

	// If we already have an active repo in memory, confirm it wasn't deleted on GitHub.
	if existingRepo != "" && existingProxy != nil {
		if m.repoExistsOnGitHub(ctx, pat, owner, existingRepo) {
			return m.Status(), nil
		}
		// User deleted it on GitHub — stop old proxy and recreate!
		existingProxy.Stop()
		m.mu.Lock()
		m.proxy = nil
		m.repoName = ""
		m.workspaceID = ""
		m.mu.Unlock()
	}

	// 1. Search GitHub for an existing OpencodeX Cloud Workspace repo first
	//    (handles logout + re-login seamlessly without creating duplicate repos!).
	foundName, foundPrivate, foundID, err := m.findExistingWorkspaceRepo(ctx, pat, owner)
	if err != nil {
		m.setError(err.Error())
		return m.Status(), err
	}

	var repoName string
	var repoID int64
	if foundName != "" {
		repoName = foundName
		repoID = foundID
		if foundPrivate {
			vis = "private"
		} else {
			vis = "public"
		}
	} else {
		// 2. Not found -> create a new random-named repo
		createdName, createdID, err := m.createRandomWorkspaceRepo(ctx, pat, vis == "private")
		if err != nil {
			m.setError(err.Error())
			return m.Status(), err
		}
		repoName = createdName
		repoID = createdID
		// Tag with topic (best-effort; description marker already identifies it)
		_ = m.applyWorkspaceTopic(ctx, pat, owner, repoName)
	}

	proxy, err := newScopedProxy(m.githubAPI, owner, repoName, pat)
	if err != nil {
		m.setError(err.Error())
		return m.Status(), err
	}

	wsID := deriveSevenDigitWorkspaceID(owner, repoName, repoID)

	m.mu.Lock()
	if m.proxy != nil {
		m.proxy.Stop()
	}
	m.repoName = repoName
	m.workspaceID = wsID
	m.visibility = vis
	m.proxy = proxy
	m.lastError = ""
	m.mu.Unlock()

	// Expose ONLY the local-only proxy URL & scoped local API key to child shells.
	// NEVER expose the real PAT or raw repo name!
	_ = os.Setenv("OCODEX_CLOUD_PROXY_URL", proxy.BaseURL())
	_ = os.Setenv("OCODEX_CLOUD_API_KEY", proxy.ScopedKey())

	// Populate initial recent runs (best-effort)
	_, _ = m.ListRuns(ctx, 8)
	return m.Status(), nil
}

// PushWorkspace uploads project source files from the local workspace to the
// Cloud Workspace repo through the local ScopedProxy (enforcing secret blocking
// and PAT scrubbing so sensitive files never leave the device).
func (m *Manager) PushWorkspace(ctx context.Context, req PushRequest) (PushResult, error) {
	proxy, pat, err := m.requireActiveProxy()
	if err != nil {
		return PushResult{}, err
	}
	rootDir := ""
	if m.ws != nil {
		resolved, jerr := m.ws.JailResolve(req.Dir)
		if jerr != nil {
			return PushResult{}, jerr
		}
		rootDir = resolved
	} else {
		rootDir = req.Dir
	}
	if rootDir == "" {
		return PushResult{}, fmt.Errorf("workspace directory is empty")
	}

	// Get current main HEAD commit SHA via ScopedProxy
	headSHA, err := m.proxyGetMainRefSHA(ctx, proxy)
	if err != nil {
		return PushResult{}, fmt.Errorf("cannot read cloud workspace main branch (if repo was deleted, recreate cloud workspace): %w", err)
	}

	type treeEntry struct {
		Path string `json:"path"`
		Mode string `json:"mode"`
		Type string `json:"type"`
		SHA  string `json:"sha"`
	}
	var entries []treeEntry
	var blocked []string
	skipped := 0

	walkErr := filepath.WalkDir(rootDir, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		rel, rerr := filepath.Rel(rootDir, path)
		if rerr != nil || rel == "." {
			return nil
		}
		relSlash := filepath.ToSlash(rel)
		name := d.Name()

		if d.IsDir() {
			if isExcludedDir(name, relSlash) {
				return filepath.SkipDir
			}
			return nil
		}
		if d.Type()&os.ModeSymlink != 0 {
			skipped++
			return nil
		}
		if reason, secret := isBlockedSecretPath(name, relSlash); secret {
			blocked = append(blocked, fmt.Sprintf("%s (%s)", relSlash, reason))
			skipped++
			return nil
		}
		info, ierr := d.Info()
		if ierr != nil || info.Size() > maxUploadFileBytes {
			skipped++
			return nil
		}
		if len(entries) >= maxUploadFilesCount {
			skipped++
			return nil
		}
		raw, rerr := os.ReadFile(path)
		if rerr != nil {
			skipped++
			return nil
		}
		// Secret-content guard: never upload the user's real PAT or leaked API keys
		if !isBinaryContent(raw) {
			text := string(raw)
			if (pat != "" && strings.Contains(text, pat)) || secretTokenRe.MatchString(text) {
				blocked = append(blocked, relSlash+" (embedded token/secret)")
				skipped++
				return nil
			}
		}

		blobSHA, berr := m.proxyCreateBlob(ctx, proxy, raw)
		if berr != nil {
			return fmt.Errorf("upload %s: %w", relSlash, berr)
		}
		mode := "100644"
		if info.Mode()&0o111 != 0 {
			mode = "100755"
		}
		entries = append(entries, treeEntry{
			Path: relSlash,
			Mode: mode,
			Type: "blob",
			SHA:  blobSHA,
		})
		return nil
	})
	if walkErr != nil {
		return PushResult{}, walkErr
	}
	if len(entries) == 0 {
		return PushResult{}, fmt.Errorf("no eligible source files found in workspace to upload (skipped=%d)", skipped)
	}

	treeSHA, err := m.proxyCreateTree(ctx, proxy, entries)
	if err != nil {
		return PushResult{}, err
	}
	msg := strings.TrimSpace(req.Message)
	if msg == "" {
		msg = "OpencodeX cloud workspace sync"
	}
	parents := []string{}
	if headSHA != "" {
		parents = []string{headSHA}
	}
	commitSHA, err := m.proxyCreateCommit(ctx, proxy, msg, treeSHA, parents)
	if err != nil {
		return PushResult{}, err
	}
	if err := m.proxyUpdateMainRef(ctx, proxy, commitSHA, false); err != nil {
		return PushResult{}, err
	}

	m.mu.Lock()
	m.lastSyncMs = time.Now().UnixMilli()
	m.lastError = ""
	m.mu.Unlock()

	return PushResult{
		CommitSHA:      commitSHA,
		FilesUploaded:  len(entries),
		FilesSkipped:   skipped,
		SecretsBlocked: blocked,
		Message:        fmt.Sprintf("Synced %d file(s) to Cloud Workspace (skipped %d, blocked %d secret(s))", len(entries), skipped, len(blocked)),
	}, nil
}

// DispatchWorkflow triggers a GitHub Actions workflow inside the Cloud Workspace
// via the local ScopedProxy.
func (m *Manager) DispatchWorkflow(ctx context.Context, req DispatchRequest) (string, error) {
	proxy, _, err := m.requireActiveProxy()
	if err != nil {
		return "", err
	}
	wf := strings.TrimSpace(req.Workflow)
	if wf == "" {
		// Auto-discover first workflow if caller omitted the filename
		discovered, derr := m.proxyFindFirstWorkflow(ctx, proxy)
		if derr != nil || discovered == "" {
			return "", fmt.Errorf("workflow filename is required (e.g. build.yml) and no existing workflow was found")
		}
		wf = discovered
	}
	ref := strings.TrimSpace(req.Ref)
	if ref == "" {
		ref = "main"
	}
	payload := map[string]any{"ref": ref}
	if len(req.Inputs) > 0 {
		payload["inputs"] = req.Inputs
	}
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPost, "actions/workflows/"+url.PathEscape(wf)+"/dispatches", payload)
	if err != nil {
		return "", err
	}
	if status != http.StatusNoContent && status != http.StatusOK && status != http.StatusCreated {
		return "", fmt.Errorf("workflow dispatch failed (HTTP %d): %s", status, truncateStr(string(body), 240))
	}
	return fmt.Sprintf("Triggered GitHub Actions workflow %q on branch %s", wf, ref), nil
}

// ListRuns fetches recent GitHub Actions workflow runs via the local ScopedProxy.
func (m *Manager) ListRuns(ctx context.Context, limit int) ([]WorkflowRunInfo, error) {
	proxy, _, err := m.requireActiveProxy()
	if err != nil {
		return nil, err
	}
	if limit <= 0 || limit > 25 {
		limit = 8
	}
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodGet, fmt.Sprintf("actions/runs?per_page=%d", limit), nil)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("list workflow runs failed (HTTP %d): %s", status, truncateStr(string(body), 200))
	}
	var parsed struct {
		WorkflowRuns []struct {
			ID         int64  `json:"id"`
			Name       string `json:"name"`
			Status     string `json:"status"`
			Conclusion string `json:"conclusion"`
			Event      string `json:"event"`
			CreatedAt  string `json:"created_at"`
			UpdatedAt  string `json:"updated_at"`
		} `json:"workflow_runs"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil {
		return nil, err
	}
	runs := make([]WorkflowRunInfo, 0, len(parsed.WorkflowRuns))
	for _, r := range parsed.WorkflowRuns {
		runs = append(runs, WorkflowRunInfo{
			ID:         r.ID,
			Name:       r.Name,
			Status:     r.Status,
			Conclusion: r.Conclusion,
			Event:      r.Event,
			CreatedAt:  r.CreatedAt,
			UpdatedAt:  r.UpdatedAt,
		})
	}
	m.mu.Lock()
	m.recentRuns = runs
	if len(runs) > 0 {
		if runs[0].Conclusion != "" {
			m.lastBuild = runs[0].Status + " · " + runs[0].Conclusion
		} else {
			m.lastBuild = runs[0].Status
		}
	}
	m.mu.Unlock()
	return runs, nil
}

// PullAndDownloadBuild downloads source code and compiled build artifacts
// (APKs, binaries, zips) from the Cloud Workspace into the local workspace.
// If req.AutoClean is true, cleans the cloud repo contents right after a
// verified local transfer while keeping the Cloud Workspace connected.
func (m *Manager) PullAndDownloadBuild(ctx context.Context, req PullRequest) (PullResult, error) {
	proxy, _, err := m.requireActiveProxy()
	if err != nil {
		return PullResult{}, err
	}
	wsRoot := ""
	if m.ws != nil {
		wsRoot = m.ws.WorkspaceDir
	}
	if wsRoot == "" {
		return PullResult{}, fmt.Errorf("local workspace root unavailable")
	}

	pullSrc := true
	if req.PullSource != nil {
		pullSrc = *req.PullSource
	}

	res := PullResult{ArtifactFiles: []string{}}

	// 1. Download & extract latest cloud source code into local workspace
	if pullSrc {
		srcTarget := strings.TrimSpace(req.SourceDir)
		var destDir string
		if srcTarget == "" {
			destDir = filepath.Join(wsRoot, "cloud_source")
		} else if m.ws != nil {
			resolved, jerr := m.ws.JailResolve(srcTarget)
			if jerr != nil {
				return res, jerr
			}
			destDir = resolved
		} else {
			destDir = srcTarget
		}
		count, terr := m.downloadAndExtractSourceTarball(ctx, proxy, destDir)
		if terr != nil {
			return res, fmt.Errorf("pull source code: %w", terr)
		}
		res.SourceDir = destDir
		res.SourceFilesPulled = count
	}

	// 2. Download & extract compiled build artifacts from target or latest run
	targetRunID := req.RunID
	if targetRunID <= 0 {
		runs, rerr := m.ListRuns(ctx, 6)
		if rerr == nil {
			for _, run := range runs {
				if run.Status == "completed" {
					targetRunID = run.ID
					break
				}
			}
		}
	}
	if targetRunID > 0 {
		res.RunID = targetRunID
		artifacts, aerr := m.listRunArtifacts(ctx, proxy, targetRunID)
		if aerr == nil && len(artifacts) > 0 {
			// v5.2.0: an explicit BuildDir (the current chat's folder) overrides
			// the workspace root as the artifact base. Invalid jail paths fall
			// back to the workspace root instead of failing the whole pull.
			buildBase := wsRoot
			if bd := strings.TrimSpace(req.BuildDir); bd != "" && m.ws != nil {
				if resolved, berr := m.ws.JailResolve(bd); berr == nil {
					buildBase = resolved
				}
			}
			buildDir := filepath.Join(buildBase, "cloud_builds", fmt.Sprintf("run_%d", targetRunID))
			_ = os.MkdirAll(buildDir, 0o755)
			for _, art := range artifacts {
				if art.Expired {
					continue
				}
				artSubDir := filepath.Join(buildDir, sanitizeFileName(art.Name))
				extracted, zerr := m.downloadAndUnzipArtifact(ctx, proxy, art.ID, artSubDir)
				if zerr != nil {
					return res, fmt.Errorf("download artifact %q: %w", art.Name, zerr)
				}
				res.ArtifactFiles = append(res.ArtifactFiles, extracted...)
			}
			res.BuildDir = buildDir
		}
	}

	if req.AutoClean {
		if _, cerr := m.CleanWorkspaceRepo(ctx, CleanRequest{PullFirst: false}); cerr != nil {
			return res, fmt.Errorf("transferred locally, but auto-clean failed: %w", cerr)
		}
		res.CleanedAfterPull = true
	}

	res.Message = fmt.Sprintf(
		"Pulled %d source file(s) and %d compiled build file(s) into local workspace%s",
		res.SourceFilesPulled,
		len(res.ArtifactFiles),
		func() string {
			if res.CleanedAfterPull {
				return " and cleaned cloud repo contents"
			}
			return ""
		}(),
	)
	return res, nil
}

// CleanWorkspaceRepo purges ALL files, commit history, and old Actions runs
// inside the Cloud Workspace repo (via a fresh orphan root commit force-pushed
// to `main` + deleting Actions runs), while KEEPING the Cloud Workspace repo
// alive and connected for the next build.
func (m *Manager) CleanWorkspaceRepo(ctx context.Context, req CleanRequest) (CleanResult, error) {
	proxy, _, err := m.requireActiveProxy()
	if err != nil {
		return CleanResult{}, err
	}

	var pulled *PullResult
	if req.PullFirst {
		pr, perr := m.PullAndDownloadBuild(ctx, PullRequest{
			SourceDir: req.SourceDir,
			AutoClean: false,
		})
		if perr != nil {
			return CleanResult{}, fmt.Errorf("pre-clean local transfer failed (aborting clean to protect your files): %w", perr)
		}
		pulled = &pr
	}

	// 1. Create a fresh orphan root commit with only a blank placeholder README
	//    and force-update refs/heads/main -> erases all code and git history!
	blobSHA, err := m.proxyCreateBlob(ctx, proxy, []byte("# Cloud Workspace\n\nReady for next build.\n"))
	if err != nil {
		return CleanResult{}, fmt.Errorf("create clean blob: %w", err)
	}
	treeSHA, err := m.proxyCreateTree(ctx, proxy, []map[string]string{{
		"path": "README.md",
		"mode": "100644",
		"type": "blob",
		"sha":  blobSHA,
	}})
	if err != nil {
		return CleanResult{}, fmt.Errorf("create clean tree: %w", err)
	}
	orphanSHA, err := m.proxyCreateCommit(ctx, proxy, "Reset cloud workspace", treeSHA, []string{})
	if err != nil {
		return CleanResult{}, fmt.Errorf("create orphan commit: %w", err)
	}
	if err := m.proxyUpdateMainRef(ctx, proxy, orphanSHA, true); err != nil {
		return CleanResult{}, fmt.Errorf("reset main branch: %w", err)
	}

	// 2. Delete previous completed workflow runs & artifacts so no build outputs linger
	deletedRuns := 0
	if runs, rerr := m.ListRuns(ctx, 25); rerr == nil {
		for _, r := range runs {
			if r.Status == "completed" {
				st, _, derr := m.proxyRequest(ctx, proxy, http.MethodDelete, fmt.Sprintf("actions/runs/%d", r.ID), nil)
				if derr == nil && (st == http.StatusNoContent || st == http.StatusOK) {
					deletedRuns++
				}
			}
		}
	}

	m.mu.Lock()
	m.lastCleanMs = time.Now().UnixMilli()
	m.recentRuns = []WorkflowRunInfo{}
	m.lastBuild = "cleaned"
	m.lastError = ""
	m.mu.Unlock()

	return CleanResult{
		OrphanCommitSHA: orphanSHA,
		RunsDeleted:     deletedRuns,
		PulledBefore:    pulled,
		Message:         fmt.Sprintf("Cloud workspace contents & history purged (%d workflow run(s) deleted). Workspace remains connected and ready.", deletedRuns),
	}, nil
}

// Disconnect logs out locally, stops the loopback ScopedProxy, and wipes the
// PAT and scoped API key from memory (the remote repo is NOT deleted so
// re-login finds it again automatically).
func (m *Manager) Disconnect() Status {
	m.mu.Lock()
	if m.proxy != nil {
		m.proxy.Stop()
		m.proxy = nil
	}
	m.connected = false
	m.pat = ""
	m.owner = ""
	m.accountURL = ""
	m.repoName = ""
	m.workspaceID = ""
	m.lastSyncMs = 0
	m.lastCleanMs = 0
	m.lastBuild = ""
	m.recentRuns = []WorkflowRunInfo{}
	m.lastError = ""
	m.mu.Unlock()
	clearCloudEnvVars()
	return m.Status()
}

// Stop shuts down the local loopback proxy cleanly during bridge shutdown.
func (m *Manager) Stop() {
	m.Disconnect()
}

// Status returns the safe public snapshot (NEVER exposing PAT or raw repo name).
func (m *Manager) Status() Status {
	m.mu.Lock()
	defer m.mu.Unlock()
	var port int
	var proxyURL string
	var maskedKey string
	proxyRunning := false
	if m.proxy != nil {
		port = m.proxy.Port()
		proxyURL = m.proxy.BaseURL()
		maskedKey = m.proxy.MaskedScopedKey()
		proxyRunning = port > 0
	}
	runs := append([]WorkflowRunInfo(nil), m.recentRuns...)
	return Status{
		Connected:        m.connected,
		GithubLogin:      m.owner,
		AccountURL:       m.accountURL,
		WorkspaceCreated: m.repoName != "" && proxyRunning,
		WorkspaceID:      m.workspaceID,
		Visibility:       m.visibility,
		AutoClean:        m.autoClean,
		ProxyRunning:     proxyRunning,
		ProxyPort:        port,
		ProxyURL:         proxyURL,
		ScopedKeyMasked:  maskedKey,
		Permissions:      []string{"contents:write", "actions:write", "workflows:write", "local-loopback-only"},
		SecretGuardOn:    true,
		LastSyncMs:       m.lastSyncMs,
		LastCleanMs:      m.lastCleanMs,
		LastBuildStatus:  m.lastBuild,
		RecentRuns:       runs,
		LastError:        m.lastError,
	}
}

func (m *Manager) setError(msg string) {
	m.mu.Lock()
	m.lastError = msg
	m.mu.Unlock()
}

func (m *Manager) requireActiveProxy() (*ScopedProxy, string, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.connected || m.proxy == nil || m.repoName == "" {
		return nil, "", fmt.Errorf("cloud workspace is not active — connect GitHub and tap Create Cloud Workspace first")
	}
	return m.proxy, m.pat, nil
}

// ── Direct GitHub control-plane calls (used ONLY by Connect & CreateOrFind) ──

func (m *Manager) githubDirectRequest(ctx context.Context, pat, method, path string, body any) (int, []byte, error) {
	var rdr io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return 0, nil, err
		}
		rdr = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, strings.TrimRight(m.githubAPI, "/")+path, rdr)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Authorization", "Bearer "+pat)
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("X-GitHub-Api-Version", "2022-11-28")
	req.Header.Set("User-Agent", "OpencodeX-CloudWorkspace/5.1.0")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return 0, nil, fmt.Errorf("GitHub request failed: %s", scrubToken(err.Error(), pat))
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 8*1024*1024))
	return resp.StatusCode, data, nil
}

func (m *Manager) fetchAuthenticatedLogin(ctx context.Context, pat string) (string, error) {
	status, body, err := m.githubDirectRequest(ctx, pat, http.MethodGet, "/user", nil)
	if err != nil {
		return "", err
	}
	if status == http.StatusUnauthorized || status == http.StatusForbidden {
		return "", fmt.Errorf("GitHub rejected this PAT (HTTP %d). Check that the token is valid and not expired.", status)
	}
	if status != http.StatusOK {
		return "", fmt.Errorf("GitHub login failed (HTTP %d): %s", status, truncateStr(string(body), 160))
	}
	var u struct {
		Login string `json:"login"`
	}
	if err := json.Unmarshal(body, &u); err != nil || strings.TrimSpace(u.Login) == "" {
		return "", fmt.Errorf("could not parse GitHub username from /user response")
	}
	return strings.TrimSpace(u.Login), nil
}

func (m *Manager) repoExistsOnGitHub(ctx context.Context, pat, owner, repo string) bool {
	status, _, err := m.githubDirectRequest(ctx, pat, http.MethodGet, "/repos/"+url.PathEscape(owner)+"/"+url.PathEscape(repo), nil)
	return err == nil && status == http.StatusOK
}

func (m *Manager) findExistingWorkspaceRepo(ctx context.Context, pat, owner string) (string, bool, int64, error) {
	status, body, err := m.githubDirectRequest(ctx, pat, http.MethodGet, "/user/repos?affiliation=owner&sort=updated&per_page=100", nil)
	if err != nil {
		return "", false, 0, err
	}
	if status != http.StatusOK {
		return "", false, 0, fmt.Errorf("could not list GitHub repositories (HTTP %d): %s", status, truncateStr(string(body), 180))
	}
	var repos []struct {
		ID          int64    `json:"id"`
		Name        string   `json:"name"`
		Private     bool     `json:"private"`
		Description string   `json:"description"`
		Topics      []string `json:"topics"`
		Owner       struct {
			Login string `json:"login"`
		} `json:"owner"`
	}
	if err := json.Unmarshal(body, &repos); err != nil {
		return "", false, 0, err
	}
	for _, r := range repos {
		if !strings.EqualFold(r.Owner.Login, owner) {
			continue
		}
		if !strings.HasPrefix(r.Name, workspaceRepoPrefix) {
			continue
		}
		hasMarker := strings.Contains(r.Description, workspaceMarker)
		if !hasMarker {
			for _, t := range r.Topics {
				if t == workspaceTopic {
					hasMarker = true
					break
				}
			}
		}
		if hasMarker {
			return r.Name, r.Private, r.ID, nil
		}
	}
	return "", false, 0, nil
}

func (m *Manager) createRandomWorkspaceRepo(ctx context.Context, pat string, isPrivate bool) (string, int64, error) {
	var rnd [6]byte
	_, _ = rand.Read(rnd[:])
	repoName := workspaceRepoPrefix + hex.EncodeToString(rnd[:])

	status, body, err := m.githubDirectRequest(ctx, pat, http.MethodPost, "/user/repos", map[string]any{
		"name":        repoName,
		"description": workspaceMarker + " Managed OpencodeX Cloud Build Workspace",
		"private":     isPrivate,
		"auto_init":   true,
		"has_issues":  false,
		"has_wiki":    false,
	})
	if err != nil {
		return "", 0, err
	}
	if status != http.StatusCreated && status != http.StatusOK {
		return "", 0, fmt.Errorf("GitHub refused workspace repo creation (HTTP %d — ensure PAT has repo + workflow permissions): %s", status, truncateStr(string(body), 200))
	}
	var created struct {
		ID   int64  `json:"id"`
		Name string `json:"name"`
	}
	if err := json.Unmarshal(body, &created); err != nil || created.Name == "" {
		return repoName, 0, nil
	}
	return created.Name, created.ID, nil
}

func (m *Manager) applyWorkspaceTopic(ctx context.Context, pat, owner, repoName string) error {
	_, _, err := m.githubDirectRequest(ctx, pat, http.MethodPut, "/repos/"+url.PathEscape(owner)+"/"+url.PathEscape(repoName)+"/topics", map[string]any{
		"names": []string{workspaceTopic},
	})
	return err
}

// ── ScopedProxy client helpers (ALL workspace data & Actions go through 127.0.0.1:<port>) ──

func (m *Manager) proxyRequest(ctx context.Context, proxy *ScopedProxy, method, subPath string, body any) (int, []byte, error) {
	var rdr io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return 0, nil, err
		}
		rdr = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, proxy.BaseURL()+"/gh/workspace/"+subPath, rdr)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 16*1024*1024))
	return resp.StatusCode, data, err
}

func (m *Manager) proxyGetMainRefSHA(ctx context.Context, proxy *ScopedProxy) (string, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodGet, "git/ref/heads/main", nil)
	if err != nil {
		return "", err
	}
	if status != http.StatusOK {
		return "", fmt.Errorf("HTTP %d: %s", status, truncateStr(string(body), 160))
	}
	var parsed struct {
		Object struct {
			SHA string `json:"sha"`
		} `json:"object"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil {
		return "", err
	}
	return parsed.Object.SHA, nil
}

func (m *Manager) proxyCreateBlob(ctx context.Context, proxy *ScopedProxy, raw []byte) (string, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPost, "git/blobs", map[string]string{
		"content":  base64.StdEncoding.EncodeToString(raw),
		"encoding": "base64",
	})
	if err != nil {
		return "", err
	}
	if status != http.StatusCreated && status != http.StatusOK {
		return "", fmt.Errorf("blob HTTP %d: %s", status, truncateStr(string(body), 160))
	}
	var parsed struct {
		SHA string `json:"sha"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil || parsed.SHA == "" {
		return "", fmt.Errorf("invalid blob response")
	}
	return parsed.SHA, nil
}

func (m *Manager) proxyCreateTree(ctx context.Context, proxy *ScopedProxy, entries any) (string, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPost, "git/trees", map[string]any{
		"tree": entries,
	})
	if err != nil {
		return "", err
	}
	if status != http.StatusCreated && status != http.StatusOK {
		return "", fmt.Errorf("tree HTTP %d: %s", status, truncateStr(string(body), 160))
	}
	var parsed struct {
		SHA string `json:"sha"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil || parsed.SHA == "" {
		return "", fmt.Errorf("invalid tree response")
	}
	return parsed.SHA, nil
}

func (m *Manager) proxyCreateCommit(ctx context.Context, proxy *ScopedProxy, msg, treeSHA string, parents []string) (string, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPost, "git/commits", map[string]any{
		"message": msg,
		"tree":    treeSHA,
		"parents": parents,
	})
	if err != nil {
		return "", err
	}
	if status != http.StatusCreated && status != http.StatusOK {
		return "", fmt.Errorf("commit HTTP %d: %s", status, truncateStr(string(body), 160))
	}
	var parsed struct {
		SHA string `json:"sha"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil || parsed.SHA == "" {
		return "", fmt.Errorf("invalid commit response")
	}
	return parsed.SHA, nil
}

func (m *Manager) proxyUpdateMainRef(ctx context.Context, proxy *ScopedProxy, sha string, force bool) error {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPatch, "git/refs/heads/main", map[string]any{
		"sha":   sha,
		"force": force,
	})
	if err != nil {
		return err
	}
	if status != http.StatusOK {
		return fmt.Errorf("update ref HTTP %d: %s", status, truncateStr(string(body), 160))
	}
	return nil
}

func (m *Manager) proxyFindFirstWorkflow(ctx context.Context, proxy *ScopedProxy) (string, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodGet, "actions/workflows", nil)
	if err != nil || status != http.StatusOK {
		return "", fmt.Errorf("list workflows failed (HTTP %d)", status)
	}
	var parsed struct {
		Workflows []struct {
			Path string `json:"path"`
		} `json:"workflows"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil || len(parsed.Workflows) == 0 {
		return "", fmt.Errorf("no workflows found")
	}
	return filepath.Base(parsed.Workflows[0].Path), nil
}

func (m *Manager) listRunArtifacts(ctx context.Context, proxy *ScopedProxy, runID int64) ([]ArtifactInfo, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodGet, fmt.Sprintf("actions/runs/%d/artifacts", runID), nil)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("artifacts HTTP %d", status)
	}
	var parsed struct {
		Artifacts []struct {
			ID          int64  `json:"id"`
			Name        string `json:"name"`
			SizeInBytes int64  `json:"size_in_bytes"`
			Expired     bool   `json:"expired"`
			CreatedAt   string `json:"created_at"`
		} `json:"artifacts"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil {
		return nil, err
	}
	out := make([]ArtifactInfo, 0, len(parsed.Artifacts))
	for _, a := range parsed.Artifacts {
		out = append(out, ArtifactInfo{
			ID:        a.ID,
			Name:      a.Name,
			SizeBytes: a.SizeInBytes,
			Expired:   a.Expired,
			CreatedAt: a.CreatedAt,
		})
	}
	return out, nil
}

func (m *Manager) downloadAndExtractSourceTarball(ctx context.Context, proxy *ScopedProxy, destDir string) (int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, proxy.BaseURL()+"/gh/workspace/tarball/main", nil)
	if err != nil {
		return 0, err
	}
	req.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return 0, fmt.Errorf("tarball download HTTP %d", resp.StatusCode)
	}
	cleanDst, err := filepath.Abs(destDir)
	if err != nil {
		return 0, err
	}
	if err := os.MkdirAll(cleanDst, 0o755); err != nil {
		return 0, err
	}
	gz, err := gzip.NewReader(io.LimitReader(resp.Body, 128*1024*1024))
	if err != nil {
		return 0, err
	}
	defer gz.Close()

	tr := tar.NewReader(gz)
	dstPrefix := cleanDst + string(os.PathSeparator)
	extracted := 0
	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return extracted, err
		}
		// Strip top-level GitHub tarball folder `<owner>-<repo>-<sha>/`
		parts := strings.SplitN(filepath.ToSlash(hdr.Name), "/", 2)
		if len(parts) < 2 || strings.TrimSpace(parts[1]) == "" {
			continue
		}
		cleanRel := filepath.Clean(parts[1])
		if cleanRel == "." || strings.HasPrefix(cleanRel, "..") || filepath.IsAbs(cleanRel) {
			continue
		}
		target := filepath.Join(cleanDst, cleanRel)
		if target != cleanDst && !strings.HasPrefix(target, dstPrefix) {
			return extracted, fmt.Errorf("archive entry escapes destination")
		}
		switch hdr.Typeflag {
		case tar.TypeDir:
			_ = os.MkdirAll(target, 0o755)
		case tar.TypeReg, tar.TypeRegA:
			if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
				return extracted, err
			}
			f, err := os.OpenFile(target, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
			if err != nil {
				return extracted, err
			}
			_, cerr := io.Copy(f, io.LimitReader(tr, maxExtractFileBytes))
			_ = f.Close()
			if cerr != nil {
				return extracted, cerr
			}
			extracted++
		}
	}
	return extracted, nil
}

func (m *Manager) downloadAndUnzipArtifact(ctx context.Context, proxy *ScopedProxy, artifactID int64, destDir string) ([]string, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, fmt.Sprintf("%s/gh/workspace/actions/artifacts/%d/zip", proxy.BaseURL(), artifactID), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("artifact zip HTTP %d", resp.StatusCode)
	}
	tmpZip, err := os.CreateTemp("", "ocx_art_*.zip")
	if err != nil {
		return nil, err
	}
	tmpPath := tmpZip.Name()
	defer os.Remove(tmpPath)
	_, cerr := io.Copy(tmpZip, io.LimitReader(resp.Body, maxExtractFileBytes))
	_ = tmpZip.Close()
	if cerr != nil {
		return nil, cerr
	}

	zr, err := zip.OpenReader(tmpPath)
	if err != nil {
		return nil, err
	}
	defer zr.Close()

	cleanDst, err := filepath.Abs(destDir)
	if err != nil {
		return nil, err
	}
	if err := os.MkdirAll(cleanDst, 0o755); err != nil {
		return nil, err
	}
	dstPrefix := cleanDst + string(os.PathSeparator)

	var files []string
	for _, zf := range zr.File {
		cleanRel := filepath.Clean(zf.Name)
		if cleanRel == "." || strings.HasPrefix(cleanRel, "..") || filepath.IsAbs(cleanRel) {
			continue
		}
		target := filepath.Join(cleanDst, cleanRel)
		if target != cleanDst && !strings.HasPrefix(target, dstPrefix) {
			return files, fmt.Errorf("zip entry escapes destination")
		}
		if zf.FileInfo().IsDir() {
			_ = os.MkdirAll(target, 0o755)
			continue
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return files, err
		}
		rc, err := zf.Open()
		if err != nil {
			return files, err
		}
		out, err := os.OpenFile(target, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
		if err != nil {
			_ = rc.Close()
			return files, err
		}
		_, copyErr := io.Copy(out, io.LimitReader(rc, maxExtractFileBytes))
		_ = out.Close()
		_ = rc.Close()
		if copyErr != nil {
			return files, copyErr
		}
		files = append(files, target)
	}
	return files, nil
}

// ── Helpers & Secret Guards ──

func normalizeVisibility(v string) string {
	if strings.EqualFold(strings.TrimSpace(v), "private") {
		return "private"
	}
	return "public"
}

func deriveSevenDigitWorkspaceID(owner, repoName string, repoID int64) string {
	h := sha256.Sum256([]byte(fmt.Sprintf("%s/%s/%d", owner, repoName, repoID)))
	num := 1000000 + (binary.BigEndian.Uint32(h[:4]) % 9000000)
	return fmt.Sprintf("CW-%07d", num)
}

func clearCloudEnvVars() {
	_ = os.Unsetenv("OCODEX_CLOUD_PROXY_URL")
	_ = os.Unsetenv("OCODEX_CLOUD_API_KEY")
}

func isExcludedDir(name, relSlash string) bool {
	switch name {
	case ".git", ".gradle", "build", "node_modules", ".idea", ".venv", "__pycache__", "cloud_builds", "cloud_source", ".aistudio", "dist", "target":
		return true
	}
	return strings.HasPrefix(relSlash, "app/build")
}

func isBlockedSecretPath(name, relSlash string) (string, bool) {
	low := strings.ToLower(name)
	lowRel := strings.ToLower(relSlash)
	switch {
	case low == ".env" || (strings.HasPrefix(low, ".env.") && low != ".env.example"):
		return "env file", true
	case low == "local.properties":
		return "local properties", true
	case low == "google-services.json":
		return "firebase credentials", true
	case strings.HasSuffix(low, ".keystore") || strings.HasSuffix(low, ".jks") || strings.HasSuffix(low, ".p12") || strings.HasSuffix(low, ".pem") || strings.HasSuffix(low, ".key"):
		return "signing/private key", true
	case strings.HasPrefix(low, "id_rsa") || strings.HasPrefix(low, "id_ed25519"):
		return "ssh private key", true
	case strings.Contains(lowRel, "secret") && strings.HasSuffix(low, ".json"):
		return "secret json", true
	}
	return "", false
}

func isBinaryContent(raw []byte) bool {
	limit := len(raw)
	if limit > 8000 {
		limit = 8000
	}
	return bytes.IndexByte(raw[:limit], 0) >= 0
}

func sanitizeFileName(name string) string {
	var b strings.Builder
	for _, r := range name {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '-' || r == '_' || r == '.' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	out := strings.Trim(b.String(), "._")
	if out == "" {
		return "artifact"
	}
	return out
}

func truncateStr(s string, max int) string {
	s = strings.TrimSpace(s)
	if len(s) <= max {
		return s
	}
	return s[:max] + "…"
}
