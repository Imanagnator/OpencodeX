package cloudws

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const (
	// High ephemeral TCP port range (49152..65535) — strictly 5 digits max per
	// TCP/IP specification, bound exclusively to loopback 127.0.0.1.
	proxyPortMin = 49152
	proxyPortMax = 65535
)

// ScopedProxy runs a dedicated loopback-only HTTP server on 127.0.0.1:<random>
// that translates a local-only custom API key (`ocx_cw_...`) into authenticated
// GitHub REST API calls STRICTLY scoped to ONE Cloud Workspace repository and
// ONLY hardcoded `contents` and `actions/workflows` endpoints.
//
// The real GitHub PAT never leaves this struct, never enters any workspace file
// or shell environment, and can never be used to access other repositories or
// delete the repository itself.
type ScopedProxy struct {
	mu           sync.RWMutex
	upstreamBase string // defaults to https://api.github.com; overridable in tests
	owner        string
	repoName     string
	realPAT      string
	scopedKey    string
	port         int
	server       *http.Server
	httpClient   *http.Client
	running      bool
}

func newScopedProxy(upstreamBase, owner, repoName, realPAT string) (*ScopedProxy, error) {
	if strings.TrimSpace(owner) == "" || strings.TrimSpace(repoName) == "" || strings.TrimSpace(realPAT) == "" {
		return nil, fmt.Errorf("owner, repoName, and PAT are required for scoped proxy")
	}
	if upstreamBase == "" {
		upstreamBase = "https://api.github.com"
	}
	keyBytes := make([]byte, 32)
	if _, err := rand.Read(keyBytes); err != nil {
		return nil, fmt.Errorf("generate scoped key: %w", err)
	}
	scopedKey := "ocx_cw_" + hex.EncodeToString(keyBytes)

	ln, port, err := listenRandomLoopbackPort()
	if err != nil {
		return nil, fmt.Errorf("bind local cloud proxy: %w", err)
	}

	p := &ScopedProxy{
		upstreamBase: strings.TrimRight(upstreamBase, "/"),
		owner:        owner,
		repoName:     repoName,
		realPAT:      realPAT,
		scopedKey:    scopedKey,
		port:         port,
		httpClient: &http.Client{
			Timeout: 90 * time.Second,
			// Prevent automatic forwarding of Authorization header across
			// third-party redirects (e.g., GitHub -> Azure Blob Storage for
			// artifact zips and codeload tarballs).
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
			http.Error(w, `{"error":"unauthorized local cloud api key"}`, http.StatusUnauthorized)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true,"scope":"contents+actions","localOnly":true}`))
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

// isAllowedWorkspacePath enforces the hardcoded permission policy:
// ONLY `contents` (files, git data, tarball) and `actions/workflows` on the
// single bound Cloud Workspace repo. Repo deletion, settings mutations,
// webhooks, collaborators, and all other repositories are strictly forbidden.
func isAllowedWorkspacePath(method, subPath string) bool {
	if subPath == "" || strings.Contains(subPath, "..") || strings.Contains(subPath, "\\") {
		return false
	}
	if unesc, err := url.PathUnescape(subPath); err != nil || strings.Contains(unesc, "..") || strings.Contains(unesc, "\\") {
		return false
	}
	clean := strings.TrimPrefix(subPath, "/")
	switch {
	// Contents & Git Data API (push, pull, orphan clean)
	case strings.HasPrefix(clean, "contents/"):
		return method == http.MethodGet || method == http.MethodPut || method == http.MethodDelete
	case clean == "contents":
		return method == http.MethodGet
	case clean == "git/blobs" || clean == "git/trees" || clean == "git/commits":
		return method == http.MethodPost
	case strings.HasPrefix(clean, "git/blobs/") || strings.HasPrefix(clean, "git/trees/") || strings.HasPrefix(clean, "git/commits/"):
		return method == http.MethodGet
	case clean == "git/ref/heads/main" || clean == "git/refs/heads/main":
		return method == http.MethodGet || method == http.MethodPatch
	case clean == "git/refs":
		return method == http.MethodPost
	case clean == "tarball/main" || clean == "zipball/main":
		return method == http.MethodGet

	// GitHub Actions & Workflows (dispatch, status, logs, artifacts, clean runs)
	case clean == "actions/workflows":
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/workflows/") && strings.HasSuffix(clean, "/dispatches"):
		return method == http.MethodPost
	case clean == "actions/runs":
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/runs/"):
		// Allow GET run/jobs/artifacts and DELETE run (for repo cleaning)
		return method == http.MethodGet || method == http.MethodDelete
	case strings.HasPrefix(clean, "actions/jobs/") && strings.HasSuffix(clean, "/logs"):
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/artifacts/") && strings.HasSuffix(clean, "/zip"):
		return method == http.MethodGet
	case strings.HasPrefix(clean, "actions/artifacts/"):
		return method == http.MethodGet || method == http.MethodDelete
	default:
		return false
	}
}

func (p *ScopedProxy) handleWorkspaceProxy(w http.ResponseWriter, r *http.Request) {
	if !p.verifyBearer(r.Header.Get("Authorization")) {
		http.Error(w, `{"error":"unauthorized: invalid local cloud workspace api key"}`, http.StatusUnauthorized)
		return
	}

	subPath := strings.TrimPrefix(r.URL.Path, "/gh/workspace/")
	if !isAllowedWorkspacePath(r.Method, subPath) {
		http.Error(w, `{"error":"forbidden: action outside hardcoded contents+actions cloud workspace scope"}`, http.StatusForbidden)
		return
	}

	p.mu.RLock()
	upstreamBase := p.upstreamBase
	owner := p.owner
	repoName := p.repoName
	pat := p.realPAT
	p.mu.RUnlock()

	if pat == "" || owner == "" || repoName == "" {
		http.Error(w, `{"error":"cloud workspace proxy is disconnected"}`, http.StatusServiceUnavailable)
		return
	}

	targetURL := fmt.Sprintf("%s/repos/%s/%s/%s", upstreamBase, url.PathEscape(owner), url.PathEscape(repoName), subPath)
	if r.URL.RawQuery != "" {
		targetURL += "?" + r.URL.RawQuery
	}

	var bodyReader io.Reader
	if r.Body != nil {
		limited := io.LimitReader(r.Body, 25*1024*1024)
		rawBody, err := io.ReadAll(limited)
		if err != nil {
			http.Error(w, `{"error":"failed reading request body"}`, http.StatusBadRequest)
			return
		}
		if len(rawBody) > 0 {
			bodyReader = bytes.NewReader(rawBody)
		}
	}

	upReq, err := http.NewRequestWithContext(r.Context(), r.Method, targetURL, bodyReader)
	if err != nil {
		http.Error(w, `{"error":"invalid upstream request"}`, http.StatusBadRequest)
		return
	}
	upReq.Header.Set("Authorization", "Bearer "+pat)
	upReq.Header.Set("Accept", "application/vnd.github+json")
	upReq.Header.Set("X-GitHub-Api-Version", "2022-11-28")
	upReq.Header.Set("User-Agent", "OpencodeX-CloudWorkspace/5.1.0")
	if ct := r.Header.Get("Content-Type"); ct != "" {
		upReq.Header.Set("Content-Type", ct)
	}

	resp, err := p.httpClient.Do(upReq)
	if err != nil {
		http.Error(w, fmt.Sprintf(`{"error":"upstream github request failed: %s"}`, scrubToken(err.Error(), pat)), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	if ct := resp.Header.Get("Content-Type"); ct != "" {
		w.Header().Set("Content-Type", ct)
	}
	w.WriteHeader(resp.StatusCode)
	// For JSON/text responses, scrub any accidental echo of the real PAT or raw repo name
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.Contains(ct, "json") || strings.Contains(ct, "text") {
		raw, _ := io.ReadAll(io.LimitReader(resp.Body, 16*1024*1024))
		safe := scrubToken(string(raw), pat)
		_, _ = io.WriteString(w, safe)
		return
	}
	_, _ = io.Copy(w, io.LimitReader(resp.Body, 256*1024*1024))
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
