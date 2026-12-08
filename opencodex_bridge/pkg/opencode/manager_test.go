package opencode

import (
	"context"
	"net/http"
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

// TestStartPublishesStatusOnlyAfterHealthy boots a fake `opencode serve` that
// really binds the --port we pass (argv[5]) and verifies that the running state
// and port are published only once the health probe passes, then verifies Stop().
func TestStartPublishesStatusOnlyAfterHealthy(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("python3 not available for the fake opencode HTTP server")
	}
	// The Manager rewrites the child env to the Android-style $PATH, so the fake
	// binary must invoke interpreters by absolute path.
	// exec replaces the shell with python3, so Kill() targets the real server process.
	// The version guard mimics the real CLI answering `--version` instantly.
	bin := writeFakeOpencode(t, "if [ \"$1\" = \"--version\" ]; then echo opencode-4.0.1-fake; exit 0; fi\nexec "+py+` -m http.server "$5" --bind 127.0.0.1 >/dev/null 2>&1`)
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
