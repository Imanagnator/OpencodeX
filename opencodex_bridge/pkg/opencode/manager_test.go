package opencode

import (
	"context"
	"encoding/base64"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"
)

// writeFakeOpencode writes a fake `opencode` binary (POSIX shell script) that the
// Manager will resolve via BinOverride and execute for real.
func writeFakeOpencode(t *testing.T, body string) string {
	t.Helper()
	bin := filepath.Join(t.TempDir(), "opencode")
	if err := os.WriteFile(bin, []byte("#!/bin/sh\n"+body+"\n"), 0o755); err != nil {
		t.Fatalf("failed to write fake opencode binary: %v", err)
	}
	return bin
}

func newTestManager(t *testing.T, bin string) *Manager {
	t.Helper()
	home := t.TempDir()
	return &Manager{
		PrefixDir:    filepath.Join(home, "usr"),
		HomeDir:      home,
		WorkspaceDir: t.TempDir(),
		BinOverride:  bin,
	}
}

// TestBuildServeArgsMatchesOpenCodeCLIContract pins the `opencode serve` flag
// contract. OpenCode 2.4.x rejects `--log-level INFO` (uppercase) with
// "Invalid value for flag --log-level" and exits instantly — this was the v4.0.0
// device-boot failure.
func TestBuildServeArgsMatchesOpenCodeCLIContract(t *testing.T) {
	args := buildServeArgs(45265)
	want := []string{"serve", "--hostname", "127.0.0.1", "--port", "45265"}
	if !reflect.DeepEqual(args[:len(want)], want) {
		t.Fatalf("unexpected serve args prefix: got %v, want %v", args[:len(want)], want)
	}
	idx := -1
	for i, a := range args {
		if a == "--log-level" {
			idx = i
			break
		}
	}
	if idx < 0 || idx+1 >= len(args) {
		t.Fatalf("--log-level flag missing from args: %v", args)
	}
	val := args[idx+1]
	found := false
	for _, allowed := range allowedLogLevels {
		if val == allowed {
			found = true
			break
		}
	}
	if !found {
		t.Fatalf("--log-level value %q is not accepted by the OpenCode CLI enum %v", val, allowedLogLevels)
	}
}

// TestStartWithRejectedFlagsLeavesNothingRunning reproduces the v4.0.0 device
// failure: `opencode serve` rejects our flags and dies immediately. Start must
// fail AND the health/status surface must never report a running server — the
// old code published cmd/port before health, so the app saw running=true for a
// process that was dying and declared "OpenCode ready" while it was dead.
func TestStartWithRejectedFlagsLeavesNothingRunning(t *testing.T) {
	script := `echo "ERROR   Invalid value for flag --log-level: \"INFO\". Expected: \"all\" | \"info\"" >&2
exit 78`
	m := newTestManager(t, writeFakeOpencode(t, script))

	err := m.Start(context.Background())
	if err == nil {
		t.Fatal("expected Start to fail when opencode serve exits before becoming healthy")
	}
	if !strings.Contains(err.Error(), "exited before becoming healthy") {
		t.Fatalf("unexpected error: %v", err)
	}
	st := m.Status(true)
	if st.Running {
		t.Fatal("status must not report running=true after a failed boot (v4.0.0 false-ready race)")
	}
	if st.Port != 0 {
		t.Fatalf("status must not publish a port for a dead server, got %d", st.Port)
	}
	if st.LastError == "" {
		t.Fatal("LastError must carry the boot failure for diagnostics")
	}
	m.Stop() // must be a no-op against an unpublished, already-dead child
	if st := m.Status(false); st.Running {
		t.Fatal("Stop after failed boot must keep running=false")
	}
}

// writeRecordingUpstream creates a fake `opencode serve` backed by a python HTTP
// server that answers GET /api/info with 200 (mode "ok", default) or 401 (mode
// "unauth") and appends `<path>|<Authorization header>` of every request to
// capturePath, so tests can assert exactly what credentials reached the upstream.
func writeRecordingUpstream(t *testing.T, capturePath, mode string) string {
	t.Helper()
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available for the fake opencode HTTP server")
	}
	pyScript := filepath.Join(t.TempDir(), "fake_upstream.py")
	code := `import http.server, json, sys
port = int(sys.argv[1])
capture = sys.argv[2]
mode = sys.argv[3] if len(sys.argv) > 3 else "ok"
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        auth = self.headers.get('Authorization', '')
        with open(capture, 'a') as f:
            f.write(self.path + '|' + auth + '\n')
        if self.path == '/api/info' and mode == 'unauth':
            self.send_response(401)
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        body = json.dumps({'version': 'fake', 'ok': True}).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *a):
        pass
http.server.HTTPServer(('127.0.0.1', port), H).serve_forever()
`
	if err := os.WriteFile(pyScript, []byte(code), 0o644); err != nil {
		t.Fatalf("failed to write upstream python script: %v", err)
	}
	// The Manager rewrites the child env to the Android-style $PATH, so the fake
	// binary must invoke interpreters by absolute path. exec replaces the shell
	// with python3, so Kill() targets the real server process.
	return writeFakeOpencode(t, "if [ \"$1\" = \"--version\" ]; then echo opencode-fake; exit 0; fi\nexec "+py+" "+pyScript+" \"$5\" "+capturePath+" "+mode)
}

// TestStartPublishesStatusOnlyAfterHealthy boots a fake `opencode serve` that
// really binds the --port we pass (argv[5]) and verifies that the running state
// and port are published only once the health probe passes, then verifies Stop().
func TestStartPublishesStatusOnlyAfterHealthy(t *testing.T) {
	bin := writeRecordingUpstream(t, filepath.Join(t.TempDir(), "capture.txt"), "ok")
	m := newTestManager(t, bin)

	if err := m.Start(context.Background()); err != nil {
		t.Fatalf("Start with healthy fake server failed: %v", err)
	}
	st := m.Status(false)
	if !st.Running {
		t.Fatal("status must report running=true after a healthy boot")
	}
	if st.Port <= 0 {
		t.Fatalf("status must publish the serving port, got %d", st.Port)
	}
	// Prove the upstream is genuinely live, not just bookkeeping.
	client := &http.Client{Timeout: 2 * time.Second}
	resp, err := client.Get("http://127.0.0.1:" + strconv.Itoa(st.Port) + "/")
	if err != nil {
		t.Fatalf("published port %d is not serving: %v", st.Port, err)
	}
	_ = resp.Body.Close()

	m.Stop()
	if st := m.Status(false); st.Running {
		t.Fatal("Stop must reset running=false")
	}
	// Give the killed server a moment to release the port, then confirm it is gone.
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if _, err := client.Get("http://127.0.0.1:" + strconv.Itoa(st.Port) + "/"); err != nil {
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
	t.Fatalf("server on published port %d is still alive after Stop()", st.Port)
}

// TestWaitHealthyFailsFastOn401 pins the v4.1.0 auth contract: OpenCode 2.4.x
// rejects unauthenticated requests with 401, and the old health check accepted
// ANY status below 500 — so a password-protected server booted "healthy" while
// every API call from the app failed with 401. A 401 must fail the boot with a
// clear error, immediately (no 45s timeout wait).
func TestWaitHealthyFailsFastOn401(t *testing.T) {
	bin := writeRecordingUpstream(t, filepath.Join(t.TempDir(), "capture.txt"), "unauth")
	m := newTestManager(t, bin)

	begin := time.Now()
	err := m.Start(context.Background())
	elapsed := time.Since(begin)
	if err == nil {
		t.Fatal("Start must fail when the upstream rejects our credentials with 401")
	}
	if !strings.Contains(err.Error(), "401") {
		t.Fatalf("error must mention the 401 rejection, got: %v", err)
	}
	if elapsed > 10*time.Second {
		t.Fatalf("401 must fail fast (got %v) — it cannot become transient", elapsed)
	}
	if st := m.Status(false); st.Running {
		t.Fatal("a 401-rejecting server must never be published as running")
	}
}

// TestBuildEnvPinsOpenCodePassword proves the child is spawned with the pinned
// OPENCODE_PASSWORD so the real CLI never generates an unknowable one.
func TestBuildEnvPinsOpenCodePassword(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), t.TempDir(), "")
	if m.ServerPassword() == "" {
		t.Fatal("NewManager must generate a server password")
	}
	found := false
	for _, kv := range m.buildEnv() {
		k, v, _ := strings.Cut(kv, "=")
		if k == "OPENCODE_PASSWORD" {
			found = true
			if v != m.ServerPassword() {
				t.Fatal("OPENCODE_PASSWORD env value must match the pinned password")
			}
		}
		if k == "Authorization" {
			t.Fatal("buildEnv must never leak the auth header")
		}
	}
	if !found {
		t.Fatal("OPENCODE_PASSWORD missing from the child environment")
	}
}

// TestProxyInjectsOpenCodeBasicAuth proves the reverse proxy strips the client's
// bridge Bearer token and injects the pinned OpenCode Basic credentials (user
// "opencode") on every relayed request — the exact fix for the device-side 401
// storm on /api/info.
func TestProxyInjectsOpenCodeBasicAuth(t *testing.T) {
	capture := filepath.Join(t.TempDir(), "capture.txt")
	bin := writeRecordingUpstream(t, capture, "ok")
	home := t.TempDir()
	m := NewManager(filepath.Join(home, "usr"), home, t.TempDir(), bin)

	if err := m.Start(context.Background()); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer m.Stop()

	req := httptest.NewRequest(http.MethodGet, "/api/opencode/x/info", nil)
	req.Header.Set("Authorization", "Bearer bridge-token-must-not-reach-upstream")
	rec := httptest.NewRecorder()
	m.ServeProxy(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("proxied /api/opencode/x/info must relay 200, got %d: %s", rec.Code, rec.Body.String())
	}

	deadline := time.Now().Add(3 * time.Second)
	var lines []string
	for time.Now().Before(deadline) {
		data, err := os.ReadFile(capture)
		if err == nil && len(data) > 0 {
			lines = strings.Split(strings.TrimSpace(string(data)), "\n")
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if len(lines) == 0 {
		t.Fatal("upstream never recorded the proxied request")
	}
	for _, line := range lines {
		path, auth, _ := strings.Cut(line, "|")
		if path != "/api/info" {
			t.Fatalf("proxy must rewrite /api/opencode/x/info to /api/info, upstream saw %q", path)
		}
		want := "Basic " + base64.StdEncoding.EncodeToString([]byte("opencode:"+m.ServerPassword()))
		if auth != want {
			t.Fatalf("upstream must receive pinned Basic credentials, got %q", auth)
		}
		if strings.Contains(auth, "bridge-token-must-not-reach-upstream") {
			t.Fatal("bridge Bearer token leaked to the upstream")
		}
	}
}

// TestStartKillsChildWhenContextCancelled ensures a Start that never becomes
// healthy is aborted promptly and the spawned child is killed, not leaked.
func TestStartKillsChildWhenContextCancelled(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available for the long-running fake opencode")
	}
	bin := writeFakeOpencode(t, "if [ \"$1\" = \"--version\" ]; then echo opencode-4.0.1-fake; exit 0; fi\nexec "+py+` -c "import time; time.sleep(60)"`)
	m := newTestManager(t, bin)

	ctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
	defer cancel()
	begin := time.Now()
	err = m.Start(ctx)
	elapsed := time.Since(begin)
	if err == nil {
		t.Fatal("expected Start to fail once the context deadline expires")
	}
	if elapsed > 8*time.Second {
		t.Fatalf("Start took %v after ctx cancellation; child should be killed promptly", elapsed)
	}
	if st := m.Status(false); st.Running {
		t.Fatal("no running state may survive a cancelled start")
	}
}

// TestAndroidWatcherNoiseIsFiltered pins the v4.1.1 log-noise contract: OpenCode 2.4.6
// config discovery keeps "entries" watches on every ancestor directory of its config
// candidates (up to "/" and "/etc"), which the Android sandbox always rejects with EACCES,
// and @parcel/watcher has no native Android backend so every directory watch first logs
// "watcher backend not supported". Both families are permanent, harmless noise on Android
// and must be suppressed by the bridge — while everything actionable stays visible.
func TestAndroidWatcherNoiseIsFiltered(t *testing.T) {
	benign := []string{
		`timestamp=2026-12-09T04:43:07.142Z level=ERROR run=x message="watcher backend not supported" directory=/data/user/0/dev.ocodex/files/home/.config/opencode platform=android http.span=313 role=server`,
		`timestamp=2026-12-09T04:43:07.153Z level=ERROR run=x message="failed to watch directory" path=/ error="Error: EACCES: permission denied, watch '/'" http.span=324 role=server`,
		`timestamp=2026-12-09T04:43:07.155Z level=ERROR run=x message="failed to watch directory" path=/data error="Error: EACCES: permission denied, watch '/data'" http.span=326 role=server`,
	}
	for _, line := range benign {
		if !isBenignAndroidWatchNoise(line) {
			t.Fatalf("expected benign filter to match: %s", line)
		}
	}
	keep := []string{
		`timestamp=... level=WARN run=x message="process daemon unavailable; spawning shell command instead" error="Executable not found in $PATH: \"opencode-pty\"" role=server`,
		`timestamp=... level=INFO run=x message="watcher started" path=/data/user/0/dev.ocodex/files/home/workspace type=entries backend=node ignores=0 role=server`,
		`timestamp=... level=ERROR run=x message="failed to watch directory" path=/home/me error="Error: ENOENT: no such file or directory, watch '/home/me'" role=server`,
		`timestamp=... level=ERROR run=x message="failed to subscribe" directory=/x cause=... role=server`,
		`server listening on http://127.0.0.1:4096`,
	}
	for _, line := range keep {
		if isBenignAndroidWatchNoise(line) {
			t.Fatalf("filter must NOT match an actionable log line: %s", line)
		}
	}
}
