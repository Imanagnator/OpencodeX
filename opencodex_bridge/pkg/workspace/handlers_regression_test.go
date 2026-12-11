package workspace

import (
	"encoding/json"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// ── P1-4: a missing explicit dir must be a 400, never a silent fallback ──────

func TestResolveDirErrMissingDirIsError(t *testing.T) {
	s := newTestService(t)
	// Empty request -> workspace (unchanged behavior).
	got, err := s.resolveDirErr("")
	if err != nil || got != filepath.Clean(s.WorkspaceDir) {
		t.Fatalf("empty dir must resolve to workspace: %v %v", got, err)
	}
	// Explicit missing dir -> error (used to silently run in the workspace).
	_, err = s.resolveDirErr("_test/does-not-exist")
	if err == nil || !strings.Contains(err.Error(), "directory not found") {
		t.Fatalf("missing explicit dir must error, got %v", err)
	}
	// Absolute path that exists outside the workspace still resolves (exec is
	// not jailed — the jail applies to the fs/* endpoints).
	dir := t.TempDir()
	got, err = s.resolveDirErr(dir)
	if err != nil || got != filepath.Clean(dir) {
		t.Fatalf("existing absolute dir must resolve: %v %v", got, err)
	}
}

func TestExecMissingDirReturns400(t *testing.T) {
	s := newTestService(t)
	body, _ := json.Marshal(ExecRequest{Command: "echo hi", Dir: "_test/nope"})
	rec := httptest.NewRecorder()
	s.HandleExec(rec, postJSON(body))
	if rec.Code != 400 {
		t.Fatalf("exec with missing dir must be 400, got %d: %s", rec.Code, rec.Body.String())
	}
	if !strings.Contains(rec.Body.String(), "directory not found") {
		t.Fatalf("error message must explain the dir problem: %s", rec.Body.String())
	}
}

func TestListFilesMissingDirReturns400(t *testing.T) {
	s := newTestService(t)
	rec := httptest.NewRecorder()
	s.HandleListFiles(rec, getReq("/api/bridge/files?dir=_test/nope"))
	if rec.Code != 400 {
		t.Fatalf("list with missing dir must be 400, got %d", rec.Code)
	}
}

// ── P1-2: timeout must bound WALL time even when grandchildren hold pipes ────

func TestExecTimeoutBoundsWallClock(t *testing.T) {
	s := newTestService(t)
	body, _ := json.Marshal(ExecRequest{Command: "sleep 5; echo done", TimeoutMs: 500})
	rec := httptest.NewRecorder()
	start := time.Now()
	s.HandleExec(rec, postJSON(body))
	elapsed := time.Since(start)
	if rec.Code != 200 {
		t.Fatalf("exec failed: %d %s", rec.Code, rec.Body.String())
	}
	var res ExecResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &res); err != nil {
		t.Fatal(err)
	}
	// The timeout must actually FIRE (elapsed close to 500 ms, not instant)
	// and must NOT wait for the orphaned `sleep 5` (P1-2: it used to take ~5 s).
	if elapsed < 400*time.Millisecond {
		t.Fatalf("timeout did not engage (command died another way): %s", elapsed)
	}
	if elapsed > 3*time.Second {
		t.Fatalf("timeout must not wait for orphaned grandchildren: took %s (durationMs=%d)", elapsed, res.DurationMs)
	}
	if strings.Contains(res.Output, "done") {
		t.Fatalf("killed command must not produce output: %q", res.Output)
	}
}

// ── P1-3: exec output is capped in RAM ───────────────────────────────────────

func TestExecOutputTruncated(t *testing.T) {
	s := newTestService(t)
	// ~8 MB of output used to buffer fully in memory before responding.
	body, _ := json.Marshal(ExecRequest{Command: "head -c 8388608 /dev/zero | tr '\\0' a", TimeoutMs: 20000})
	rec := httptest.NewRecorder()
	s.HandleExec(rec, postJSON(body))
	if rec.Code != 200 {
		t.Fatalf("exec failed: %d %s", rec.Code, rec.Body.String())
	}
	var res ExecResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &res); err != nil {
		t.Fatal(err)
	}
	if len(res.Output) > execMaxOutputBytes+512 {
		t.Fatalf("output not capped: %d bytes", len(res.Output))
	}
	if !strings.Contains(res.Output, "truncated") {
		t.Fatalf("truncation marker missing: %q", res.Output)
	}
}

// ── BoundedBuffer unit ───────────────────────────────────────────────────────

func TestBoundedBuffer(t *testing.T) {
	b := NewBoundedBuffer(10)
	b.WriteString("0123456789")
	if b.String() != "0123456789" || b.TruncationNote() != "" {
		t.Fatalf("exact-fit buffer wrong: %q %q", b.String(), b.TruncationNote())
	}
	b.WriteString("abcdef")
	if b.String() != "0123456789" {
		t.Fatalf("cap exceeded: %q", b.String())
	}
	if b.TruncationNote() == "" {
		t.Fatal("truncation note missing")
	}
}
