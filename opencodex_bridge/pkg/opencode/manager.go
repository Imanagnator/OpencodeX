package opencode

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	startTimeout  = 45 * time.Second
	maxLogEntries = 400
	// startRetryThrottle stops ServeProxy from spawning a doomed `opencode serve`
	// child on every incoming request while boot keeps failing (v4.0.0 spawned one
	// dead process per chat poll — the repeated CLI help+error storm in device logs).
	startRetryThrottle = 3 * time.Second
)

// allowedLogLevels mirrors the exact --log-level enum accepted by the OpenCode CLI
// (2.4.x: "all" | "trace" | "debug" | "info" | "warn" | "warning" | "error" | "fatal" | "none").
// Any other value OR casing (e.g. "INFO") makes `opencode serve` exit immediately
// with "Invalid value for flag --log-level".
var allowedLogLevels = []string{"all", "trace", "debug", "info", "warn", "warning", "error", "fatal", "none"}

// serveLogLevel is the log level passed to `opencode serve`; it must stay lowercase — see allowedLogLevels.
const serveLogLevel = "info"

// buildServeArgs pins the exact `opencode serve` invocation contract so unit tests
// can guard the flag spelling against the real OpenCode CLI.
func buildServeArgs(port int) []string {
	return []string{
		"serve",
		"--hostname", "127.0.0.1",
		"--port", strconv.Itoa(port),
		"--print-logs",
		"--log-level", serveLogLevel,
	}
}

// Status describes the current state of the managed native OpenCode server process.
type Status struct {
	Running     bool     `json:"running"`
	Installed   bool     `json:"installed"`
	BinaryPath  string   `json:"binaryPath"`
	Version     string   `json:"version"`
	Port        int      `json:"port"`
	StartedAtMs int64    `json:"startedAtMs"`
	LastError   string   `json:"lastError,omitempty"`
	Logs        []string `json:"logs,omitempty"`
}

// Manager owns the native Bionic `opencode serve` child process, monitors its health,
// streams its logs, and reverse-proxies OpenCode HTTP + SSE traffic cleanly.
type Manager struct {
	PrefixDir    string
	HomeDir      string
	WorkspaceDir string
	BinOverride  string

	// OpenCode 2.4.x `serve` is password-protected by default (HTTP Basic auth,
	// username "opencode"). We pin our own random password via the
	// OPENCODE_PASSWORD env var so no password is ever generated/printed by the
	// child, and every health check + proxied request is authenticated.
	//
	// v4.5.4 security boundary audit (report 3.12) — verified against the
	// actual code paths, NOT upstream assumptions:
	//   * OPENCODE_PASSWORD MUST stay in the OpenCode child's environment:
	//     it is the only documented credential mechanism of the bundled
	//     binary (see the HTTP 401 handling in ServeProxy). Removing it
	//     would break bridge<->OpenCode auth entirely.
	//   * Bridge-spawned shells NEVER see it: workspace.shellEnv builds a
	//     fixed env set (no os.Environ() pass-through), and the bridge
	//     process itself does not receive OPENCODE_PASSWORD from the app.
	//   * Shell/PTY children spawned BY OpenCode inherit its environment
	//     (upstream behavior, outside our control without patching the
	//     bundled binary). This is a documented same-UID boundary, listed
	//     in docs/SECURITY.md.
	serverPassword     string
	upstreamAuthHeader string // precomputed "Basic ..." header value

	mu          sync.Mutex
	cmd         *exec.Cmd
	exited      chan struct{}
	port        int
	startedAtMs int64
	lastErr     string
	lastFailAt  time.Time // guards ServeProxy against spawn storms after a failed boot
	stopGen     uint64    // bumped by Stop() to abort in-flight Start attempts
	logs        []string
	proxy       *httputil.ReverseProxy
	starting    bool
	version     string
}

func NewManager(prefixDir, homeDir, workspaceDir, binOverride string) *Manager {
	m := &Manager{
		PrefixDir:    prefixDir,
		HomeDir:      homeDir,
		WorkspaceDir: workspaceDir,
		BinOverride:  strings.TrimSpace(binOverride),
	}
	if pw, err := generateServerPassword(); err == nil && pw != "" {
		m.serverPassword = pw
		m.upstreamAuthHeader = "Basic " + base64.StdEncoding.EncodeToString([]byte("opencode:"+pw))
	}
	return m
}

// ServerPassword exposes the pinned OPENCODE_PASSWORD value (tests + diagnostics only;
// it is never published through any HTTP endpoint).
func (m *Manager) ServerPassword() string { return m.serverPassword }

// generateServerPassword returns a URL-safe 32-character random password.
func generateServerPassword() (string, error) {
	buf := make([]byte, 24)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return base64.RawURLEncoding.EncodeToString(buf), nil
}

func (m *Manager) ResolveBinary() (string, error) {
	candidates := []string{}
	if m.BinOverride != "" {
		candidates = append(candidates, m.BinOverride)
	}
	if envBin := strings.TrimSpace(os.Getenv("OPENCODE_BIN")); envBin != "" {
		candidates = append(candidates, envBin)
	}
	if m.PrefixDir != "" {
		candidates = append(candidates,
			filepath.Join(m.PrefixDir, "bin", "opencode"),
			filepath.Join(m.PrefixDir, "libexec", "opencode", "opencode.bin"),
		)
	}
	if m.HomeDir != "" {
		candidates = append(candidates,
			filepath.Join(m.HomeDir, ".opencode", "bin", "opencode"),
			filepath.Join(m.HomeDir, ".local", "bin", "opencode"),
		)
	}
	if p, err := exec.LookPath("opencode"); err == nil {
		candidates = append(candidates, p)
	}

	for _, c := range candidates {
		if fi, err := os.Stat(c); err == nil && !fi.IsDir() {
			return c, nil
		}
	}
	return "", errors.New("opencode binary not installed in $PREFIX/bin/opencode yet")
}

func (m *Manager) buildEnv() []string {
	tmpDir := filepath.Join(m.PrefixDir, "tmp")
	_ = os.MkdirAll(tmpDir, 0o755)
	_ = os.MkdirAll(m.HomeDir, 0o755)
	_ = os.MkdirAll(m.WorkspaceDir, 0o755)

	certPath := filepath.Join(m.PrefixDir, "etc", "tls", "cert.pem")
	if _, err := os.Stat(certPath); err != nil {
		alt := filepath.Join(m.HomeDir, ".oc-etc", "cacert.pem")
		if _, err2 := os.Stat(alt); err2 == nil {
			certPath = alt
		}
	}

	envMap := make(map[string]string)
	for _, kv := range os.Environ() {
		if k, v, ok := strings.Cut(kv, "="); ok {
			// Avoid leaking LD_PRELOAD from mismatched hosts into OpenCode
			if k == "LD_PRELOAD" {
				continue
			}
			// P1-6: BRIDGE_AUTH_TOKEN is the bridge's own inbound Bearer
			// secret. The OpenCode child (and every shell tool IT spawns)
			// must never inherit it — otherwise prompt-injected package
			// scripts could replay the bridge API.
			if k == "BRIDGE_AUTH_TOKEN" {
				continue
			}
			envMap[k] = v
		}
	}

	if m.serverPassword != "" {
		// Pin the Basic-auth password (username "opencode") so the child never
		// generates a random one that clients could not discover.
		envMap["OPENCODE_PASSWORD"] = m.serverPassword
	}

	envMap["PREFIX"] = m.PrefixDir
	envMap["HOME"] = m.HomeDir
	envMap["PWD"] = m.WorkspaceDir
	envMap["TMPDIR"] = tmpDir
	envMap["BUN_TMPDIR"] = tmpDir
	envMap["PATH"] = filepath.Join(m.PrefixDir, "bin") + ":/system/bin:/system/xbin"
	envMap["LD_LIBRARY_PATH"] = filepath.Join(m.PrefixDir, "lib")
	envMap["TERM"] = "xterm-256color"
	envMap["LANG"] = "C.UTF-8"
	envMap["NO_COLOR"] = "1"
	envMap["OPENCODE_DISABLE_AUTOUPDATE"] = "1"
	envMap["XDG_CONFIG_HOME"] = filepath.Join(m.HomeDir, ".config")
	envMap["XDG_DATA_HOME"] = filepath.Join(m.HomeDir, ".local", "share")
	envMap["XDG_CACHE_HOME"] = filepath.Join(m.HomeDir, ".cache")
	envMap["XDG_STATE_HOME"] = filepath.Join(m.HomeDir, ".local", "state")
	if certPath != "" {
		envMap["SSL_CERT_FILE"] = certPath
		envMap["CURL_CA_BUNDLE"] = certPath
		envMap["NODE_EXTRA_CA_CERTS"] = certPath
		envMap["GIT_SSL_CAINFO"] = certPath
	}

	out := make([]string, 0, len(envMap))
	for k, v := range envMap {
		out = append(out, k+"="+v)
	}
	return out
}

func (m *Manager) appendLog(line string) {
	clean := strings.TrimRight(line, "\r\n")
	if clean == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	m.logs = append(m.logs, clean)
	if len(m.logs) > maxLogEntries {
		m.logs = m.logs[len(m.logs)-maxLogEntries:]
	}
}

func (m *Manager) runningLocked() bool {
	if m.cmd == nil || m.exited == nil {
		return false
	}
	select {
	case <-m.exited:
		return false
	default:
		return true
	}
}

func (m *Manager) Status(includeLogs bool) Status {
	bin, err := m.ResolveBinary()
	installed := err == nil
	m.mu.Lock()
	defer m.mu.Unlock()
	st := Status{
		Running:     m.runningLocked(),
		Installed:   installed,
		BinaryPath:  bin,
		Version:     m.version,
		Port:        m.port,
		StartedAtMs: m.startedAtMs,
		LastError:   m.lastErr,
	}
	if includeLogs {
		st.Logs = append([]string(nil), m.logs...)
	}
	return st
}

// Start launches `opencode serve` on a free loopback port and waits until `/api/info` responds.
func (m *Manager) Start(ctx context.Context) error {
	m.mu.Lock()
	if m.runningLocked() {
		m.mu.Unlock()
		return nil
	}
	if m.starting {
		m.mu.Unlock()
		return errors.New("opencode server is already starting")
	}
	m.starting = true
	m.lastErr = ""
	startGen := m.stopGen
	m.mu.Unlock()

	defer func() {
		m.mu.Lock()
		m.starting = false
		m.mu.Unlock()
	}()

	bin, err := m.ResolveBinary()
	if err != nil {
		m.setLastError(err.Error())
		return err
	}

	port, err := pickFreePort()
	if err != nil {
		m.setLastError(err.Error())
		return err
	}

	// Best-effort version probe (non-fatal)
	if ver := m.probeVersion(bin); ver != "" {
		m.mu.Lock()
		m.version = ver
		m.mu.Unlock()
	}

	cmd := exec.Command(bin, buildServeArgs(port)...)
	cmd.Dir = m.WorkspaceDir
	cmd.Env = m.buildEnv()

	stdoutPipe, err := cmd.StdoutPipe()
	if err != nil {
		m.setLastError(err.Error())
		return err
	}
	cmd.Stderr = cmd.Stdout

	if err := cmd.Start(); err != nil {
		m.setLastError(err.Error())
		return fmt.Errorf("failed to start %s: %w", bin, err)
	}

	exited := make(chan struct{})
	targetURL, _ := url.Parse(fmt.Sprintf("http://127.0.0.1:%d", port))
	rp := httputil.NewSingleHostReverseProxy(targetURL)
	rp.FlushInterval = -1 // zero-buffering for SSE streams!
	rp.ErrorHandler = func(w http.ResponseWriter, r *http.Request, proxyErr error) {
		http.Error(w, fmt.Sprintf(`{"error":"opencode upstream unavailable: %s"}`, proxyErr.Error()), http.StatusBadGateway)
	}

	m.appendLog(fmt.Sprintf("Started native Bionic OpenCode (%s) on 127.0.0.1:%d", filepath.Base(bin), port))

	go func() {
		sc := bufio.NewScanner(stdoutPipe)
		sc.Buffer(make([]byte, 32*1024), 512*1024)
		suppressed := 0
		for sc.Scan() {
			line := sc.Text()
			if isBenignAndroidWatchNoise(line) {
				suppressed++
				continue
			}
			fmt.Println("[opencode]", line)
			m.appendLog(line)
		}
		if suppressed > 0 {
			summary := fmt.Sprintf("suppressed %d benign Android file-watcher log lines (ancestor-dir EACCES / backend fallback — inherent to the Android sandbox, see bridge source)", suppressed)
			fmt.Println("[opencode]", summary)
			m.appendLog(summary)
		}
		waitErr := cmd.Wait()
		if waitErr != nil {
			m.appendLog(fmt.Sprintf("OpenCode process exited: %v", waitErr))
		} else {
			m.appendLog("OpenCode process exited cleanly")
		}
		close(exited)
	}()

	waitCtx, cancel := context.WithTimeout(ctx, startTimeout)
	defer cancel()
	if err := m.waitHealthy(waitCtx, port, exited); err != nil {
		m.setLastError(err.Error())
		// The child is NOT published to m.cmd before health passes, so m.Stop()
		// cannot see it — kill it directly to avoid orphaned `opencode serve` procs.
		killAndWait(cmd, exited)
		return err
	}

	m.mu.Lock()
	if m.stopGen != startGen {
		// Stop()/Restart() ran while health was pending: abort instead of publishing
		// a process the caller already asked to stop.
		m.mu.Unlock()
		killAndWait(cmd, exited)
		return errors.New("opencode start aborted by stop request")
	}
	// Publish ONLY after the server is verified healthy. Publishing earlier made
	// /api/bridge/health report running=true for a process that was still dying —
	// the root cause of the v4.0.0 false "OpenCode ready" app state.
	m.cmd = cmd
	m.exited = exited
	m.port = port
	m.startedAtMs = time.Now().UnixMilli()
	m.proxy = rp
	m.lastFailAt = time.Time{}
	m.mu.Unlock()
	return nil
}

// isBenignAndroidWatchNoise filters two OpenCode 2.4.6 log families that are unfixable
// sandbox noise on Android (verified against the upstream sources and real device logs):
//
//  1. "watcher backend not supported" — @parcel/watcher has no native Android binding,
//     so OpenCode always falls back to the node fs.watch backend by design.
//
//  2. "failed to watch directory" with EACCES on ancestor directories — config discovery
//     (packages/core/src/config/watch.ts) keeps an "entries" watch on the parent of every
//     config candidate up to "/" and "/etc"; the Android sandbox can never grant watches
//     above the app's own directories. Every real watch inside $HOME/$PREFIX starts fine.
//
// Everything else — including the "process daemon unavailable" warning and any watch
// error that is NOT EACCES — stays visible.
func isBenignAndroidWatchNoise(line string) bool {
	if strings.Contains(line, `"watcher backend not supported"`) {
		return true
	}
	return strings.Contains(line, `"failed to watch directory"`) && strings.Contains(line, "EACCES")
}

// killAndWait force-terminates a spawned-but-unhealthy `opencode serve` child and
// reaps it so no zombie process leaks.
func killAndWait(cmd *exec.Cmd, exited <-chan struct{}) {
	if cmd == nil || cmd.Process == nil {
		return
	}
	_ = cmd.Process.Kill()
	if exited != nil {
		select {
		case <-exited:
		case <-time.After(3 * time.Second):
		}
	}
}

func (m *Manager) Stop() {
	m.mu.Lock()
	m.stopGen++ // aborts any in-flight Start that has not published yet
	cmd := m.cmd
	exited := m.exited
	m.cmd = nil
	m.proxy = nil
	m.port = 0
	m.mu.Unlock()

	killAndWait(cmd, exited)
}

func (m *Manager) Restart(ctx context.Context) error {
	m.Stop()
	return m.Start(ctx)
}

// ServeProxy relays incoming requests (rewriting `/api/opencode/x/...` -> `/api/...`) to `opencode serve`.
func (m *Manager) ServeProxy(w http.ResponseWriter, r *http.Request) {
	m.mu.Lock()
	running := m.runningLocked()
	rp := m.proxy
	m.mu.Unlock()

	if !running || rp == nil {
		m.mu.Lock()
		throttled := !m.lastFailAt.IsZero() && time.Since(m.lastFailAt) < startRetryThrottle
		lastErr := m.lastErr
		m.mu.Unlock()
		if throttled {
			// A start attempt just failed: never spawn another doomed child per request.
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusServiceUnavailable)
			_, _ = fmt.Fprintf(w, `{"error":%q}`, "opencode upstream is down (start throttled): "+lastErr)
			return
		}
		if err := m.Start(r.Context()); err != nil {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusServiceUnavailable)
			_, _ = fmt.Fprintf(w, `{"error":%q}`, err.Error())
			return
		}
		m.mu.Lock()
		rp = m.proxy
		m.mu.Unlock()
	}

	reqCopy := r.Clone(r.Context())
	if strings.HasPrefix(reqCopy.URL.Path, "/api/opencode/x/") {
		reqCopy.URL.Path = "/api/" + strings.TrimPrefix(reqCopy.URL.Path, "/api/opencode/x/")
		if reqCopy.URL.RawPath != "" && strings.HasPrefix(reqCopy.URL.RawPath, "/api/opencode/x/") {
			reqCopy.URL.RawPath = "/api/" + strings.TrimPrefix(reqCopy.URL.RawPath, "/api/opencode/x/")
		}
	}
	// Strip bridge auth header before forwarding to local loopback OpenCode server,
	// then inject the pinned OpenCode Basic credentials — OpenCode 2.4.x rejects
	// unauthenticated requests with 401 (Basic realm="Secure Area").
	reqCopy.Header.Del("Authorization")
	if m.upstreamAuthHeader != "" {
		reqCopy.Header.Set("Authorization", m.upstreamAuthHeader)
	}
	rp.ServeHTTP(w, reqCopy)
}

func (m *Manager) setLastError(msg string) {
	m.mu.Lock()
	m.lastErr = msg
	m.lastFailAt = time.Now()
	m.mu.Unlock()
	m.appendLog("ERROR: " + msg)
}

func (m *Manager) probeVersion(bin string) string {
	// `--version` prints near-instantly; keep the probe short so the whole Start()
	// stays inside the app's 50s boot budget (45s health wait + probe).
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, bin, "--version")
	cmd.Dir = m.WorkspaceDir
	cmd.Env = m.buildEnv()
	out, err := cmd.Output()
	if err != nil {
		return ""
	}
	return strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(string(out)), "opencode"))
}

// waitHealthy polls the child until its API answers. OpenCode 2.4.x serves the
// API password-protected, so the probe sends the pinned Basic credentials.
// P2-2: a bare 2xx is NOT enough — unknown routes fall through to OpenCode's
// SPA fallback and return 200 text/html. A response only counts as healthy
// when it is a 2xx whose Content-Type is JSON and whose body parses as a JSON
// object (/api/info answers {"version":...}; /global/health answers a JSON
// status). 401 (wrong/absent password) is reported explicitly.
func (m *Manager) waitHealthy(ctx context.Context, port int, exited <-chan struct{}) error {
	client := &http.Client{Timeout: 1200 * time.Millisecond}
	auth := m.upstreamAuthHeader
	urls := []string{
		fmt.Sprintf("http://127.0.0.1:%d/api/info", port),
		fmt.Sprintf("http://127.0.0.1:%d/global/health", port),
	}
	ticker := time.NewTicker(300 * time.Millisecond)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return fmt.Errorf("opencode serve did not become healthy on 127.0.0.1:%d within %s", port, startTimeout)
		case <-exited:
			return errors.New("opencode serve exited before becoming healthy")
		case <-ticker.C:
			for _, u := range urls {
				req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
				if err != nil {
					continue
				}
				req.Header.Set("Accept", "application/json")
				if auth != "" {
					req.Header.Set("Authorization", auth)
				}
				resp, err := client.Do(req)
				if err != nil {
					continue
				}
				isJSON := strings.Contains(strings.ToLower(resp.Header.Get("Content-Type")), "json")
				body, _ := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
				_ = resp.Body.Close()
				code := resp.StatusCode
				if code == http.StatusUnauthorized {
					return errors.New("opencode serve rejected the bridge credentials (HTTP 401) — OPENCODE_PASSWORD mismatch")
				}
				if code >= 200 && code < 300 && isJSON && json.Valid(body) {
					return nil
				}
			}
		}
	}
}

func pickFreePort() (int, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port, nil
}
