package cloudws

import (
	"archive/tar"
	"archive/zip"
	"bytes"
	"compress/gzip"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"io/fs"
	"math"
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
	maxUploadFileBytes  = 2 * 1024 * 1024 // 2 MB per source file
	maxUploadFilesCount = 450
	maxExtractFileBytes = 200 * 1024 * 1024 // 200 MB per artifact (APKs/binaries)
)

var (
	githubOwnerRe = regexp.MustCompile(`^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$`)
	githubRepoRe  = regexp.MustCompile(`^[A-Za-z0-9._-]{1,100}$`)
	secretTokenRe = regexp.MustCompile(`(?:github_pat_[A-Za-z0-9_]{20,}|ghp_[A-Za-z0-9]{20,}|gho_[A-Za-z0-9]{20,}|ghs_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z\-_]{30,}|sk-[A-Za-z0-9]{20,}|sk-ant-[A-Za-z0-9\-_]{20,})`)
)

// Manager owns the authenticated GitHub Workspace Automation lifecycle:
// - Encrypted GitHub account login (PAT held strictly in RAM)
// - Dropdown repository listing & single-repo strict Lock/Unlock
// - 1-tap Execution Mode switching ("local" <-> "github") with local build lock
// - Local loopback ScopedProxy (non-destructive Contents + Actions + Workflows ONLY)
// - Live GitHub API rate-limit tracking (Used / Max / Remaining / Reset)
// - Server-enforced 15..20s push cooldown between pushes
// - Safe push/dispatch/runs/pull into the active Project Space folder (zero repo purging!)
type Manager struct {
	mu              sync.Mutex
	pushMu          sync.Mutex
	ws              *workspace.Service
	githubAPI       string // https://api.github.com (overridable in tests)
	httpClient      *http.Client
	nowFn           func() time.Time // overridable in tests for cooldown verification
	connected       bool
	pat             string // kept strictly in memory; persisted ONLY encrypted in Android Keystore
	owner           string
	accountURL      string
	executionMode   string // "local" | "github"
	repoLocked      bool
	lockedOwner     string
	lockedRepo      string
	lockedBranch    string
	lockedPrivate   bool
	pushCooldownSec int
	lastPushAt      time.Time
	rateLimit       RateLimitInfo
	availableRepos  []RepoInfo
	proxy           *ScopedProxy
	lastSyncMs      int64
	lastBuild       string
	recentRuns      []WorkflowRunInfo
	lastError       string
}

func NewManager(ws *workspace.Service) *Manager {
	return &Manager{
		ws:              ws,
		githubAPI:       "https://api.github.com",
		httpClient:      &http.Client{Timeout: 60 * time.Second},
		nowFn:           time.Now,
		executionMode:   ModeLocal,
		pushCooldownSec: DefaultPushCooldownSeconds,
		availableRepos:  []RepoInfo{},
		recentRuns:      []WorkflowRunInfo{},
	}
}

func (m *Manager) now() time.Time {
	if m.nowFn != nil {
		return m.nowFn()
	}
	return time.Now()
}

// NormalizeGitHubOwner accepts:
//   - "https://github.com/xxxxx"
//   - "github.com/xxxxx"
//   - "https://github.com/xxxxx/abcd" (automatically removes "/abcd")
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
// normalized GitHub account link (if provided), fetches accessible repositories
// for the Settings dropdown, and captures live GitHub API rate limits.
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
		m.setError(err.Error())
		return m.Status(), err
	}
	if expectedOwner != "" && !strings.EqualFold(expectedOwner, userLogin) {
		msg := fmt.Errorf("PAT belongs to @%s, which does not match github.com/%s", userLogin, expectedOwner)
		m.setError(msg.Error())
		return m.Status(), msg
	}

	m.mu.Lock()
	if m.proxy != nil {
		m.proxy.Stop()
		m.proxy = nil
	}
	m.connected = true
	m.pat = pat
	m.owner = userLogin
	m.accountURL = "https://github.com/" + userLogin
	m.repoLocked = false
	m.lockedOwner = ""
	m.lockedRepo = ""
	m.lockedBranch = ""
	m.lockedPrivate = false
	m.executionMode = ModeLocal
	if req.PushCooldownSeconds > 0 {
		m.pushCooldownSec = clampCooldownSeconds(req.PushCooldownSeconds)
	}
	m.recentRuns = []WorkflowRunInfo{}
	m.lastBuild = ""
	m.lastError = ""
	m.mu.Unlock()

	clearGitHubEnvVars()

	// Populate dropdown repos and rate-limit meter immediately (best-effort)
	_, _ = m.ListRepos(ctx)
	_, _ = m.RefreshRateLimit(ctx)

	return m.Status(), nil
}

// ListRepos fetches the authenticated user's accessible repositories for the
// Settings dropdown selector.
func (m *Manager) ListRepos(ctx context.Context) ([]RepoInfo, error) {
	m.mu.Lock()
	if !m.connected || m.pat == "" {
		m.mu.Unlock()
		return nil, fmt.Errorf("connect your GitHub account first")
	}
	pat := m.pat
	m.mu.Unlock()

	status, body, err := m.githubDirectRequest(ctx, pat, http.MethodGet, "/user/repos?affiliation=owner,collaborator,organization_member&sort=updated&per_page=100", nil)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("could not list GitHub repositories (HTTP %d): %s", status, truncateStr(string(body), 180))
	}
	var rawRepos []struct {
		ID            int64  `json:"id"`
		Name          string `json:"name"`
		FullName      string `json:"full_name"`
		Private       bool   `json:"private"`
		DefaultBranch string `json:"default_branch"`
		UpdatedAt     string `json:"updated_at"`
		Owner         struct {
			Login string `json:"login"`
		} `json:"owner"`
	}
	if err := json.Unmarshal(body, &rawRepos); err != nil {
		return nil, fmt.Errorf("parse repositories: %w", err)
	}
	repos := make([]RepoInfo, 0, len(rawRepos))
	for _, r := range rawRepos {
		owner := strings.TrimSpace(r.Owner.Login)
		name := strings.TrimSpace(r.Name)
		if owner == "" || name == "" {
			continue
		}
		branch := strings.TrimSpace(r.DefaultBranch)
		if branch == "" {
			branch = "main"
		}
		full := strings.TrimSpace(r.FullName)
		if full == "" {
			full = owner + "/" + name
		}
		repos = append(repos, RepoInfo{
			ID:            r.ID,
			Owner:         owner,
			Name:          name,
			FullName:      full,
			Private:       r.Private,
			DefaultBranch: branch,
			UpdatedAt:     r.UpdatedAt,
		})
	}

	m.mu.Lock()
	m.availableRepos = repos
	m.mu.Unlock()
	return repos, nil
}

// LockRepo locks the GitHub Workspace strictly to a single user-selected
// repository from the dropdown, starts the local loopback ScopedProxy bound
// exclusively to that repository, and activates the requested execution mode.
func (m *Manager) LockRepo(ctx context.Context, req LockRepoRequest) (Status, error) {
	m.mu.Lock()
	if !m.connected || m.pat == "" {
		m.mu.Unlock()
		return m.Status(), fmt.Errorf("connect your GitHub account first")
	}
	pat := m.pat
	defaultOwner := m.owner
	m.mu.Unlock()

	owner, repoName, err := parseOwnerRepo(req.RepoFullName, defaultOwner)
	if err != nil {
		m.setError(err.Error())
		return m.Status(), err
	}

	// Verify repository exists & is accessible with this PAT, and read its real default branch.
	status, body, err := m.githubDirectRequest(ctx, pat, http.MethodGet, "/repos/"+url.PathEscape(owner)+"/"+url.PathEscape(repoName), nil)
	if err != nil {
		m.setError(err.Error())
		return m.Status(), err
	}
	if status != http.StatusOK {
		msg := fmt.Errorf("cannot access repository %s/%s (HTTP %d — verify PAT grants Contents, Actions, and Workflows Read & Write on this repo)", owner, repoName, status)
		m.setError(msg.Error())
		return m.Status(), msg
	}
	var meta struct {
		Name          string `json:"name"`
		Private       bool   `json:"private"`
		DefaultBranch string `json:"default_branch"`
		Owner         struct {
			Login string `json:"login"`
		} `json:"owner"`
	}
	if err := json.Unmarshal(body, &meta); err == nil {
		if strings.TrimSpace(meta.Owner.Login) != "" {
			owner = strings.TrimSpace(meta.Owner.Login)
		}
		if strings.TrimSpace(meta.Name) != "" {
			repoName = strings.TrimSpace(meta.Name)
		}
	}
	branch := strings.TrimSpace(meta.DefaultBranch)
	if branch == "" {
		branch = strings.TrimSpace(req.DefaultBranch)
	}
	if branch == "" {
		branch = "main"
	}
	isPrivate := meta.Private
	if req.Private != nil && body == nil {
		isPrivate = *req.Private
	}

	proxy, err := newScopedProxy(m.githubAPI, owner, repoName, branch, pat, m.recordRateLimit)
	if err != nil {
		m.setError(err.Error())
		return m.Status(), err
	}

	mode := ModeGitHub
	if reqMode := normalizeMode(req.ExecutionMode); reqMode != "" {
		mode = reqMode
	}

	m.mu.Lock()
	if m.proxy != nil {
		m.proxy.Stop()
	}
	m.proxy = proxy
	m.repoLocked = true
	m.lockedOwner = owner
	m.lockedRepo = repoName
	m.lockedBranch = branch
	m.lockedPrivate = isPrivate
	m.executionMode = mode
	if req.PushCooldownSeconds > 0 {
		m.pushCooldownSec = clampCooldownSeconds(req.PushCooldownSeconds)
	}
	m.recentRuns = []WorkflowRunInfo{}
	m.lastBuild = ""
	m.lastError = ""
	m.mu.Unlock()

	publishGitHubEnvVars(proxy.BaseURL(), proxy.ScopedKey(), owner+"/"+repoName, mode)

	// Populate initial recent runs (best-effort)
	_, _ = m.ListRuns(ctx, 8)
	return m.Status(), nil
}

// UnlockRepo releases the locked repository, stops the scoped loopback proxy,
// and safely switches execution mode back to Local Workspace while staying
// logged in to GitHub so the user can choose another repo from the dropdown.
func (m *Manager) UnlockRepo() Status {
	m.mu.Lock()
	if m.proxy != nil {
		m.proxy.Stop()
		m.proxy = nil
	}
	m.repoLocked = false
	m.lockedOwner = ""
	m.lockedRepo = ""
	m.lockedBranch = ""
	m.lockedPrivate = false
	m.executionMode = ModeLocal
	m.recentRuns = []WorkflowRunInfo{}
	m.lastBuild = ""
	m.lastError = ""
	m.mu.Unlock()
	clearGitHubEnvVars()
	return m.Status()
}

// SetExecutionMode toggles between "local" (Local Workspace — local builds
// allowed) and "github" (GitHub Workspace — local builds blocked, strict locked
// repo isolation enforced).
func (m *Manager) SetExecutionMode(rawMode string) (Status, error) {
	mode := normalizeMode(rawMode)
	if mode == "" {
		return m.Status(), fmt.Errorf("executionMode must be %q or %q", ModeLocal, ModeGitHub)
	}
	m.mu.Lock()
	if mode == ModeGitHub {
		if !m.connected || !m.repoLocked || m.proxy == nil || m.lockedOwner == "" || m.lockedRepo == "" {
			m.mu.Unlock()
			return m.Status(), fmt.Errorf("select and lock a GitHub repository first before switching to GitHub Workspace")
		}
	}
	m.executionMode = mode
	m.lastError = ""
	var proxyURL, scopedKey, fullName string
	if m.proxy != nil && m.repoLocked {
		proxyURL = m.proxy.BaseURL()
		scopedKey = m.proxy.ScopedKey()
		fullName = m.lockedOwner + "/" + m.lockedRepo
	}
	m.mu.Unlock()

	if proxyURL != "" {
		publishGitHubEnvVars(proxyURL, scopedKey, fullName, mode)
	} else {
		_ = os.Setenv("OCODEX_WORKSPACE_MODE", mode)
	}
	return m.Status(), nil
}

// SetPushCooldown updates the enforced cooldown between pushes (strictly clamped
// to 15..20 seconds).
func (m *Manager) SetPushCooldown(seconds int) Status {
	clamped := clampCooldownSeconds(seconds)
	m.mu.Lock()
	m.pushCooldownSec = clamped
	m.mu.Unlock()
	return m.Status()
}

// RefreshRateLimit calls GitHub's free `/rate_limit` endpoint (0 quota cost)
// and updates the live core API quota snapshot.
func (m *Manager) RefreshRateLimit(ctx context.Context) (RateLimitInfo, error) {
	m.mu.Lock()
	if !m.connected || m.pat == "" {
		m.mu.Unlock()
		return RateLimitInfo{}, fmt.Errorf("connect your GitHub account first")
	}
	pat := m.pat
	m.mu.Unlock()

	status, body, err := m.githubDirectRequest(ctx, pat, http.MethodGet, "/rate_limit", nil)
	if err != nil {
		return RateLimitInfo{}, err
	}
	if status != http.StatusOK {
		return RateLimitInfo{}, fmt.Errorf("rate limit fetch failed (HTTP %d)", status)
	}
	var parsed struct {
		Resources struct {
			Core struct {
				Limit     int   `json:"limit"`
				Used      int   `json:"used"`
				Remaining int   `json:"remaining"`
				Reset     int64 `json:"reset"`
			} `json:"core"`
		} `json:"resources"`
		Rate struct {
			Limit     int   `json:"limit"`
			Used      int   `json:"used"`
			Remaining int   `json:"remaining"`
			Reset     int64 `json:"reset"`
		} `json:"rate"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil {
		return RateLimitInfo{}, err
	}
	core := parsed.Resources.Core
	if core.Limit == 0 && parsed.Rate.Limit > 0 {
		core = parsed.Rate
	}
	if core.Used == 0 && core.Limit > 0 && core.Remaining <= core.Limit {
		core.Used = core.Limit - core.Remaining
	}
	rl := RateLimitInfo{
		Limit:       core.Limit,
		Used:        core.Used,
		Remaining:   core.Remaining,
		ResetAtUnix: core.Reset,
		UpdatedAtMs: m.now().UnixMilli(),
	}
	m.recordRateLimit(rl)
	return rl, nil
}

// PushWorkspace uploads project source files from the local workspace to the
// locked GitHub repository through the local ScopedProxy, enforcing:
// 1. Server-side 15..20s push cooldown between pushes
// 2. Secret Guard (blocks .env, keystores, SSH keys, embedded PAT/API tokens)
// 3. Non-force fast-forward commit update on the locked repo's default branch
func (m *Manager) PushWorkspace(ctx context.Context, req PushRequest) (PushResult, error) {
	m.pushMu.Lock()
	defer m.pushMu.Unlock()

	proxy, pat, branch, cooldownSec, err := m.requireActiveProxyWithCooldownCheck()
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

	// Get current HEAD commit SHA of the locked repo's default branch via ScopedProxy.
	headSHA, err := m.proxyGetBranchRefSHA(ctx, proxy, branch)
	if err != nil {
		return PushResult{}, fmt.Errorf("cannot read locked repo branch %q (ensure the repo is initialized and PAT has Contents Read & Write): %w", branch, err)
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
		// Secret-content guard: never upload the user's real PAT or leaked API keys.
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
		return PushResult{}, fmt.Errorf("no eligible source files found in workspace to push (skipped=%d)", skipped)
	}

	// Base tree on headSHA so pushing a project subfolder preserves existing repo files safely!
	treeSHA, err := m.proxyCreateTree(ctx, proxy, headSHA, entries)
	if err != nil {
		return PushResult{}, err
	}
	msg := strings.TrimSpace(req.Message)
	if msg == "" {
		msg = "OpencodeX GitHub workspace sync"
	}
	parents := []string{}
	if headSHA != "" {
		parents = []string{headSHA}
	}
	commitSHA, err := m.proxyCreateCommit(ctx, proxy, msg, treeSHA, parents)
	if err != nil {
		return PushResult{}, err
	}
	// Strictly non-force update (force=false). Force-push is also hard-blocked in ScopedProxy.
	if err := m.proxyUpdateBranchRef(ctx, proxy, branch, commitSHA); err != nil {
		return PushResult{}, err
	}

	pushedAt := m.now()
	nextAllowed := pushedAt.Add(time.Duration(cooldownSec) * time.Second).UnixMilli()

	m.mu.Lock()
	m.lastPushAt = pushedAt
	m.lastSyncMs = pushedAt.UnixMilli()
	m.lastError = ""
	lockedFull := m.lockedOwner + "/" + m.lockedRepo
	m.mu.Unlock()

	return PushResult{
		CommitSHA:           commitSHA,
		FilesUploaded:       len(entries),
		FilesSkipped:        skipped,
		SecretsBlocked:      blocked,
		CooldownSeconds:     cooldownSec,
		NextPushAllowedAtMs: nextAllowed,
		Message: fmt.Sprintf(
			"Pushed %d file(s) to %s@%s (skipped %d, blocked %d secret(s); next push in %ds)",
			len(entries), lockedFull, branch, skipped, len(blocked), cooldownSec,
		),
	}, nil
}

// DispatchWorkflow triggers a GitHub Actions workflow inside the locked GitHub
// Workspace repository via the local ScopedProxy.
func (m *Manager) DispatchWorkflow(ctx context.Context, req DispatchRequest) (string, error) {
	proxy, _, branch, err := m.requireActiveProxy()
	if err != nil {
		return "", err
	}
	wf := strings.TrimSpace(req.Workflow)
	if wf == "" {
		discovered, derr := m.proxyFindFirstWorkflow(ctx, proxy)
		if derr != nil || discovered == "" {
			return "", fmt.Errorf("workflow filename is required (e.g. build.yml) and no existing workflow was found")
		}
		wf = discovered
	}
	ref := strings.TrimSpace(req.Ref)
	if ref == "" {
		ref = branch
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

// ListRuns fetches recent GitHub Actions workflow runs for the locked repo via
// the local ScopedProxy.
func (m *Manager) ListRuns(ctx context.Context, limit int) ([]WorkflowRunInfo, error) {
	proxy, _, _, err := m.requireActiveProxy()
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
// (APKs, binaries, zips) from the locked GitHub Workspace into the active
// local Project Space / workspace folder. Never modifies or purges the remote repo.
func (m *Manager) PullAndDownloadBuild(ctx context.Context, req PullRequest) (PullResult, error) {
	proxy, _, branch, err := m.requireActiveProxy()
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

	// 1. Download & extract latest source code into local workspace / active project folder
	if pullSrc {
		srcTarget := strings.TrimSpace(req.SourceDir)
		var destDir string
		if srcTarget == "" {
			destDir = filepath.Join(wsRoot, "github_source")
		} else if m.ws != nil {
			resolved, jerr := m.ws.JailResolve(srcTarget)
			if jerr != nil {
				return res, jerr
			}
			destDir = resolved
		} else {
			destDir = srcTarget
		}
		count, terr := m.downloadAndExtractSourceTarball(ctx, proxy, branch, destDir)
		if terr != nil {
			return res, fmt.Errorf("pull source code: %w", terr)
		}
		res.SourceDir = destDir
		res.SourceFilesPulled = count
	}

	// 2. Download & extract compiled build artifacts from target or latest completed run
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
			// Preserve v5.2.0 Project Spaces: an explicit BuildDir (the active
			// project/chat folder) overrides the workspace root as artifact base.
			buildBase := wsRoot
			if bd := strings.TrimSpace(req.BuildDir); bd != "" && m.ws != nil {
				if resolved, berr := m.ws.JailResolve(bd); berr == nil {
					buildBase = resolved
				}
			}
			buildDir := filepath.Join(buildBase, "github_builds", fmt.Sprintf("run_%d", targetRunID))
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

	res.Message = fmt.Sprintf(
		"Pulled %d source file(s) and %d compiled build file(s) into local workspace",
		res.SourceFilesPulled,
		len(res.ArtifactFiles),
	)
	return res, nil
}

// Disconnect logs out locally, stops the loopback ScopedProxy, switches back to
// Local Workspace mode, and wipes the PAT from memory. Never touches any remote repo.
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
	m.executionMode = ModeLocal
	m.repoLocked = false
	m.lockedOwner = ""
	m.lockedRepo = ""
	m.lockedBranch = ""
	m.lockedPrivate = false
	m.lastPushAt = time.Time{}
	m.rateLimit = RateLimitInfo{}
	m.availableRepos = []RepoInfo{}
	m.lastSyncMs = 0
	m.lastBuild = ""
	m.recentRuns = []WorkflowRunInfo{}
	m.lastError = ""
	m.mu.Unlock()
	clearGitHubEnvVars()
	return m.Status()
}

// Stop shuts down the local loopback proxy cleanly during bridge shutdown.
func (m *Manager) Stop() {
	m.Disconnect()
}

// Status returns the safe public snapshot (NEVER exposing the real PAT).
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
	lockedFull := ""
	if m.repoLocked && m.lockedOwner != "" && m.lockedRepo != "" {
		lockedFull = m.lockedOwner + "/" + m.lockedRepo
	}
	cooldownSec := clampCooldownSeconds(m.pushCooldownSec)
	var nextAllowedMs int64
	remSec := 0
	if !m.lastPushAt.IsZero() {
		nextAt := m.lastPushAt.Add(time.Duration(cooldownSec) * time.Second)
		if rem := nextAt.Sub(m.now()); rem > 0 {
			nextAllowedMs = nextAt.UnixMilli()
			remSec = int(math.Ceil(rem.Seconds()))
		}
	}
	mode := m.executionMode
	if mode != ModeGitHub {
		mode = ModeLocal
	}
	localBlocked := mode == ModeGitHub && m.connected && m.repoLocked && proxyRunning
	runs := append([]WorkflowRunInfo(nil), m.recentRuns...)
	repos := append([]RepoInfo(nil), m.availableRepos...)
	return Status{
		Connected:            m.connected,
		GithubLogin:          m.owner,
		AccountURL:           m.accountURL,
		ExecutionMode:        mode,
		RepoLocked:           m.repoLocked && proxyRunning,
		LockedRepoFullName:   lockedFull,
		LockedRepoOwner:      m.lockedOwner,
		LockedRepoName:       m.lockedRepo,
		LockedRepoBranch:     m.lockedBranch,
		LockedRepoPrivate:    m.lockedPrivate,
		LocalBuildBlocked:    localBlocked,
		ProxyRunning:         proxyRunning,
		ProxyPort:            port,
		ProxyURL:             proxyURL,
		ScopedKeyMasked:      maskedKey,
		Permissions:          []string{"contents:write", "actions:write", "workflows:write", "no-delete", "single-repo-lock"},
		SecretGuardOn:        true,
		PushCooldownSeconds:  cooldownSec,
		NextPushAllowedAtMs:  nextAllowedMs,
		CooldownRemainingSec: remSec,
		RateLimit:            m.rateLimit,
		AvailableRepos:       repos,
		LastSyncMs:           m.lastSyncMs,
		LastBuildStatus:      m.lastBuild,
		RecentRuns:           runs,
		LastError:            m.lastError,
	}
}

func (m *Manager) setError(msg string) {
	m.mu.Lock()
	m.lastError = msg
	m.mu.Unlock()
}

func (m *Manager) recordRateLimit(rl RateLimitInfo) {
	if rl.Limit <= 0 && rl.Remaining <= 0 && rl.Used <= 0 {
		return
	}
	m.mu.Lock()
	m.rateLimit = rl
	m.mu.Unlock()
}

func (m *Manager) requireActiveProxy() (*ScopedProxy, string, string, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.connected || !m.repoLocked || m.proxy == nil || m.lockedRepo == "" {
		return nil, "", "", fmt.Errorf("GitHub Workspace repo is not locked — connect GitHub, select a repository from the dropdown, and tap Lock Repo first")
	}
	branch := m.lockedBranch
	if branch == "" {
		branch = "main"
	}
	return m.proxy, m.pat, branch, nil
}

func (m *Manager) requireActiveProxyWithCooldownCheck() (*ScopedProxy, string, string, int, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.connected || !m.repoLocked || m.proxy == nil || m.lockedRepo == "" {
		return nil, "", "", 0, fmt.Errorf("GitHub Workspace repo is not locked — connect GitHub, select a repository from the dropdown, and tap Lock Repo first")
	}
	cooldownSec := clampCooldownSeconds(m.pushCooldownSec)
	if !m.lastPushAt.IsZero() {
		nextAt := m.lastPushAt.Add(time.Duration(cooldownSec) * time.Second)
		if rem := nextAt.Sub(m.now()); rem > 0 {
			return nil, "", "", cooldownSec, &CooldownError{
				RemainingSeconds: int(math.Ceil(rem.Seconds())),
				NextAllowedAtMs:  nextAt.UnixMilli(),
			}
		}
	}
	branch := m.lockedBranch
	if branch == "" {
		branch = "main"
	}
	return m.proxy, m.pat, branch, cooldownSec, nil
}

// ── Direct GitHub control-plane calls (Connect, ListRepos, LockRepo verify, RateLimit) ──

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
	req.Header.Set("User-Agent", "OpencodeX-GitHubWorkspace/5.3.0")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return 0, nil, fmt.Errorf("GitHub request failed: %s", scrubToken(err.Error(), pat))
	}
	defer resp.Body.Close()
	if rl, ok := parseRateLimitHeaders(resp.Header); ok {
		m.recordRateLimit(rl)
	}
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

// ── ScopedProxy client helpers (ALL locked-repo data & Actions go through 127.0.0.1:<port>) ──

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

func (m *Manager) proxyGetBranchRefSHA(ctx context.Context, proxy *ScopedProxy, branch string) (string, error) {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodGet, "git/ref/heads/"+branch, nil)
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

func (m *Manager) proxyCreateTree(ctx context.Context, proxy *ScopedProxy, baseTreeSHA string, entries any) (string, error) {
	payload := map[string]any{"tree": entries}
	if baseTreeSHA != "" {
		payload["base_tree"] = baseTreeSHA
	}
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPost, "git/trees", payload)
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

func (m *Manager) proxyUpdateBranchRef(ctx context.Context, proxy *ScopedProxy, branch, sha string) error {
	status, body, err := m.proxyRequest(ctx, proxy, http.MethodPatch, "git/refs/heads/"+branch, map[string]any{
		"sha":   sha,
		"force": false,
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

func (m *Manager) downloadAndExtractSourceTarball(ctx context.Context, proxy *ScopedProxy, branch, destDir string) (int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, proxy.BaseURL()+"/gh/workspace/tarball/"+branch, nil)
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

func parseOwnerRepo(raw, defaultOwner string) (string, string, error) {
	s := strings.TrimSpace(raw)
	s = strings.TrimSuffix(s, ".git")
	s = strings.Trim(s, "/")
	if s == "" {
		return "", "", fmt.Errorf("select a repository from the dropdown first")
	}
	var owner, repo string
	if strings.Contains(s, "/") {
		parts := strings.Split(s, "/")
		if len(parts) != 2 {
			return "", "", fmt.Errorf("invalid repository name %q (expected owner/repo)", raw)
		}
		owner = strings.TrimSpace(parts[0])
		repo = strings.TrimSpace(parts[1])
	} else {
		owner = strings.TrimSpace(defaultOwner)
		repo = s
	}
	if !githubOwnerRe.MatchString(owner) || !githubRepoRe.MatchString(repo) || repo == "." || repo == ".." {
		return "", "", fmt.Errorf("invalid repository %q", raw)
	}
	return owner, repo, nil
}

func normalizeMode(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case ModeLocal:
		return ModeLocal
	case ModeGitHub:
		return ModeGitHub
	default:
		return ""
	}
}

func clampCooldownSeconds(sec int) int {
	if sec < MinPushCooldownSeconds {
		return MinPushCooldownSeconds
	}
	if sec > MaxPushCooldownSeconds {
		return MaxPushCooldownSeconds
	}
	return sec
}

func publishGitHubEnvVars(proxyURL, scopedKey, lockedRepoFull, mode string) {
	_ = os.Setenv("OCODEX_GITHUB_PROXY_URL", proxyURL)
	_ = os.Setenv("OCODEX_GITHUB_API_KEY", scopedKey)
	_ = os.Setenv("OCODEX_GITHUB_LOCKED_REPO", lockedRepoFull)
	_ = os.Setenv("OCODEX_WORKSPACE_MODE", mode)
	// Keep legacy alias env vars in sync for child scripts
	_ = os.Setenv("OCODEX_CLOUD_PROXY_URL", proxyURL)
	_ = os.Setenv("OCODEX_CLOUD_API_KEY", scopedKey)
}

func clearGitHubEnvVars() {
	_ = os.Unsetenv("OCODEX_GITHUB_PROXY_URL")
	_ = os.Unsetenv("OCODEX_GITHUB_API_KEY")
	_ = os.Unsetenv("OCODEX_GITHUB_LOCKED_REPO")
	_ = os.Setenv("OCODEX_WORKSPACE_MODE", ModeLocal)
	_ = os.Unsetenv("OCODEX_CLOUD_PROXY_URL")
	_ = os.Unsetenv("OCODEX_CLOUD_API_KEY")
}

func isExcludedDir(name, relSlash string) bool {
	switch name {
	case ".git", ".gradle", "build", "node_modules", ".idea", ".venv", "__pycache__", "cloud_builds", "cloud_source", "github_builds", "github_source", ".aistudio", "dist", "target":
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
