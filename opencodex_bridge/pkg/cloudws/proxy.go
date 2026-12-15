package cloudws

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	// High ephemeral TCP port range (49152..65535), bound exclusively to
	// loopback 127.0.0.1.
	proxyPortMin = 49152
	proxyPortMax = 65535
)

// ScopedProxy runs a dedicated loopback-only HTTP server on 127.0.0.1:<random>
// that translates a local-only custom API key (`ocx_gh_...`) into authenticated
// GitHub REST API calls STRICTLY locked to ONE user-selected repository and
// ONLY hardcoded non-destructive `contents`, `actions`, and `workflows` endpoints.
//
// Security invariants:
// - The real GitHub PAT never leaves this struct or enters any workspace file/env.
// - Access to any other repository is impossible (owner/repo are hardcoded in URL).
// - DELETE requests and force-pushes (`force: true`) are hard-blocked (403).
type ScopedProxy struct {
	mu            sync.RWMutex
	upstreamBase  string // defaults to https://api.github.com; overridable in tests
	owner         string
	repoName      string
	defaultBranch string
	realPAT       string
	scopedKey     string
	port          int
	server        *http.Server
	httpClient    *http.Client
	onRateLimit   func(RateLimitInfo)
	running       bool
}

func newScopedProxy(upstreamBase, owner, repoName, defaultBranch, realPAT string, onRateLimit func(RateLimitInfo)) (*ScopedProxy, error) {
	if strings.TrimSpace(owner) == "" || strings.TrimSpace(repoName) == "" || strings.TrimSpace(realPAT) == "" {
		return nil, fmt.Errorf("owner, repoName, and PAT are required for scoped proxy")
	}
	if upstreamBase == "" {
		upstreamBase = "https://api.github.com"
	}
	branch := strings.TrimSpace(defaultBranch)
	if branch == "" {
		branch = "main"
	}
	keyBytes := make([]byte, 32)
	if _, err := rand.Read(keyBytes); err != nil {
		return nil, fmt.Errorf("generate scoped key: %w", err)
	}
	scopedKey := "ocx_gh_" + hex.EncodeToString(keyBytes)

	ln, port, err := listenRandomLoopbackPort()
	if err != nil {
		return nil, fmt.Errorf("bind local github proxy: %w", err)
	}

	p := &ScopedProxy{
		upstreamBase:  strings.TrimRight(upstreamBase, "/"),
		owner:         owner,
		repoName:      repoName,
		defaultBranch: branch,
		realPAT:       realPAT,
		scopedKey:     scopedKey,
		port:          port,
		onRateLimit:   onRateLimit,
		httpClient: &http.Client{
			Timeout: 90 * time.Second,
			// Never forward Authorization header across third-party redirects
			// (e.g., GitHub -> Azure Blob Storage for artifact zips and tarballs).
			CheckRedirect: func(req *http.Request, via []*http.Request) error {
				if len(via) >= 6 {
					return fmt.Errorf("too many redirects")
				}
				if len(via) > 0 && !strings.EqualFold(req.URL.Host, via[0].URL.Host) {
					req.Header.Del("Authorization")
				}
				return nil
			},
		},
		running: true,
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/gh/workspace/", p.handleWorkspaceProxy)
	mux.HandleFunc("/health", func(w http.ResponseWriter, r *http.Request) {
		if !p.verifyBearer(r.Header.Get("Authorization")) {
			http.Error(w, `{"error":"unauthorized local github api key"}`, http.StatusUnauthorized)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true,"scope":"contents+actions+workflows","localOnly":true,"purgeDisabled":true}`))
	})

	p.server = &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 15 * time.Second,
	}

	go func() {
		_ = p.server.Serve(ln)
	}()

	return p, nil
}

func (p *ScopedProxy) Port() int {
	p.mu.RLock()
	defer p.mu.RUnlock()
	return p.port
}

func (p *ScopedProxy) BaseURL() string {
	p.mu.RLock()
	defer p.mu.RUnlock()
	if !p.running || p.port <= 0 {
		return ""
	}
	return fmt.Sprintf("http://127.0.0.1:%d", p.port)
}

func (p *ScopedProxy) ScopedKey() string {
	p.mu.RLock()
	defer p.mu.RUnlock()
	return p.scopedKey
}

func (p *ScopedProxy) MaskedScopedKey() string {
	k := p.ScopedKey()
	if len(k) < 16 {
		return ""
	}
	return k[:11] + "…" + k[len(k)-4:]
}

func (p *ScopedProxy) DefaultBranch() string {
	p.mu.RLock()
	defer p.mu.RUnlock()
	return p.defaultBranch
}

func (p *ScopedProxy) Stop() {
	p.mu.Lock()
	srv := p.server
	p.running = false
	p.realPAT = ""
	p.scopedKey = ""
	p.server = nil
	p.mu.Unlock()
	if srv != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		_ = srv.Shutdown(ctx)
	}
}

func (p *ScopedProxy) verifyBearer(hdr string) bool {
	p.mu.RLock()
	expected := p.scopedKey
	active := p.running
	p.mu.RUnlock()
	if !active || expected == "" {
		return false
	}
	if !strings.HasPrefix(hdr, "Bearer ") {
		return false
	}
	got := strings.TrimSpace(strings.TrimPrefix(hdr, "Bearer "))
	return subtle.ConstantTimeCompare([]byte(got), []byte(expected)) == 1
}

// isAllowedWorkspacePath enforces the hardcoded non-destructive permission policy:
// ONLY `contents`, `actions`, and `workflows` on the single locked repository.
// DELETE operations, repo purging, repo settings mutations, webhooks,
// collaborators, and all other repositories are strictly forbidden.
func isAllowedWorkspacePath(method, subPath, defaultBranch string) bool {
	if method == http.MethodDelete {
		return false
	}
	if subPath == "" || strings.Contains(subPath, "..") || strings.Contains(subPath, "\\") {
		return false
	}
	if unesc, err := url.PathUnescape(subPath); err != nil || strings.Contains(unesc, "..") || strings.Contains(unesc, "\\") {
		return false
	}
	clean := strings.TrimPrefix(subPath, "/")
	branch := strings.TrimSpace(defaultBranch)
	if branch == "" {
		branch = "main"
	}

	switch {
	// Contents & Git Data API (read & non-destructive write only; NO DELETE)
	case strings.HasPrefix(clean, "contents/"):
		return method == http.MethodGet || method == http.MethodPut
	case clean == "contents":
		return method == http.MethodGet
	case clean == "git/blobs" || clean == "git/trees" || clean == "git/commits":
		return method == http.MethodPost
	case strings.HasPrefix(clean, "git/blobs/") || strings.HasPrefix(clean, "git/trees/") || strings.HasPrefix(clean, "git/commits/"):
		return method == http.MethodGet
	case clean == "git/ref/heads/"+branch || clean == "git/refs/heads/"+branch:
		return method == http.MethodGet || method == http.MethodPatch
	case clean == "git/refs":
		return method == http.MethodPost
	case clean == "tarball/"+branch || clean == "zipball/"+branch:
		return method == http.MethodGet

	// GitHub Actions & Workflows (dispatch, status, logs, artifact downloads ONLY; NO DELETE)
	case clean == "actions/workflows":
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/workflows/") && strings.HasSuffix(clean, "/dispatches"):
		return method == http.MethodPost
	case clean == "actions/runs":
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/runs/"):
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/jobs/") && strings.HasSuffix(clean, "/logs"):
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/artifacts/") && strings.HasSuffix(clean, "/zip"):
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/artifacts/"):
		return method == http.MethodGet
	default:
		return false
	}
}

func (p *ScopedProxy) handleWorkspaceProxy(w http.ResponseWriter, r *http.Request) {
	if !p.verifyBearer(r.Header.Get("Authorization")) {
		http.Error(w, `{"error":"unauthorized: invalid local github workspace api key"}`, http.StatusUnauthorized)
		return
	}

	p.mu.RLock()
	upstreamBase := p.upstreamBase
	owner := p.owner
	repoName := p.repoName
	branch := p.defaultBranch
	pat := p.realPAT
	onRateLimit := p.onRateLimit
	p.mu.RUnlock()

	subPath := strings.TrimPrefix(r.URL.Path, "/gh/workspace/")
	if !isAllowedWorkspacePath(r.Method, subPath, branch) {
		http.Error(w, `{"error":"forbidden: action outside hardcoded non-destructive contents+actions+workflows locked repo scope"}`, http.StatusForbidden)
		return
	}

	if pat == "" || owner == "" || repoName == "" {
		http.Error(w, `{"error":"github workspace proxy is disconnected"}`, http.StatusServiceUnavailable)
		return
	}

	var rawBody []byte
	if r.Body != nil {
		limited := io.LimitReader(r.Body, 25*1024*1024)
		var err error
		rawBody, err = io.ReadAll(limited)
		if err != nil {
			http.Error(w, `{"error":"failed reading request body"}`, http.StatusBadRequest)
			return
		}
	}

	// Hard-block force-push / history-rewrite attempts on git ref updates.
	if r.Method == http.MethodPatch && strings.HasPrefix(strings.TrimPrefix(subPath, "/"), "git/refs/") && len(rawBody) > 0 {
		var patchBody struct {
			Force bool `json:"force"`
		}
		if json.Unmarshal(rawBody, &patchBody) == nil && patchBody.Force {
			http.Error(w, `{"error":"forbidden: force-push and repo history wiping are permanently disabled"}`, http.StatusForbidden)
			return
		}
	}

	targetURL := fmt.Sprintf("%s/repos/%s/%s/%s", upstreamBase, url.PathEscape(owner), url.PathEscape(repoName), subPath)
	if r.URL.RawQuery != "" {
		targetURL += "?" + r.URL.RawQuery
	}

	var bodyReader io.Reader
	if len(rawBody) > 0 {
		bodyReader = bytes.NewReader(rawBody)
	}

	upReq, err := http.NewRequestWithContext(r.Context(), r.Method, targetURL, bodyReader)
	if err != nil {
		http.Error(w, `{"error":"invalid upstream request"}`, http.StatusBadRequest)
		return
	}
	upReq.Header.Set("Authorization", "Bearer "+pat)
	upReq.Header.Set("Accept", "application/vnd.github+json")
	upReq.Header.Set("X-GitHub-Api-Version", "2022-11-28")
	upReq.Header.Set("User-Agent", "OpencodeX-GitHubWorkspace/5.3.0")
	if ct := r.Header.Get("Content-Type"); ct != "" {
		upReq.Header.Set("Content-Type", ct)
	}

	resp, err := p.httpClient.Do(upReq)
	if err != nil {
		http.Error(w, fmt.Sprintf(`{"error":"upstream github request failed: %s"}`, scrubToken(err.Error(), pat)), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	if onRateLimit != nil {
		if rl, ok := parseRateLimitHeaders(resp.Header); ok {
			onRateLimit(rl)
		}
	}

	if ct := resp.Header.Get("Content-Type"); ct != "" {
		w.Header().Set("Content-Type", ct)
	}
	w.WriteHeader(resp.StatusCode)

	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.Contains(ct, "json") || strings.Contains(ct, "text") {
		raw, _ := io.ReadAll(io.LimitReader(resp.Body, 16*1024*1024))
		safe := scrubToken(string(raw), pat)
		_, _ = io.WriteString(w, safe)
		return
	}
	_, _ = io.Copy(w, io.LimitReader(resp.Body, 256*1024*1024))
}

func parseRateLimitHeaders(h http.Header) (RateLimitInfo, bool) {
	limitStr := strings.TrimSpace(h.Get("X-RateLimit-Limit"))
	remStr := strings.TrimSpace(h.Get("X-RateLimit-Remaining"))
	if limitStr == "" && remStr == "" {
		return RateLimitInfo{}, false
	}
	limit, errL := strconv.Atoi(limitStr)
	rem, errR := strconv.Atoi(remStr)
	if errL != nil && errR != nil {
		return RateLimitInfo{}, false
	}
	used, errU := strconv.Atoi(strings.TrimSpace(h.Get("X-RateLimit-Used")))
	if errU != nil && limit >= rem && limit > 0 {
		used = limit - rem
	}
	resetUnix, _ := strconv.ParseInt(strings.TrimSpace(h.Get("X-RateLimit-Reset")), 10, 64)
	return RateLimitInfo{
		Limit:       limit,
		Used:        used,
		Remaining:   rem,
		ResetAtUnix: resetUnix,
		UpdatedAtMs: time.Now().UnixMilli(),
	}, true
}

func scrubToken(s, secret string) string {
	if secret == "" {
		return s
	}
	return strings.ReplaceAll(s, secret, "[REDACTED]")
}

func listenRandomLoopbackPort() (net.Listener, int, error) {
	span := uint32(proxyPortMax - proxyPortMin + 1)
	var b [4]byte
	for i := 0; i < 24; i++ {
		if _, err := rand.Read(b[:]); err == nil {
			port := proxyPortMin + int(binary.BigEndian.Uint32(b[:])%span)
			ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port))
			if err == nil {
				return ln, port, nil
			}
		}
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, 0, err
	}
	tcpAddr, ok := ln.Addr().(*net.TCPAddr)
	if !ok {
		_ = ln.Close()
		return nil, 0, fmt.Errorf("unexpected listener address")
	}
	return ln, tcpAddr.Port, nil
}
