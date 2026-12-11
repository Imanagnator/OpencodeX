package harness

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// ── P1-1: the harness grep/glob tools share the jail — symlinked entries that
// point outside the workspace must never contribute content or paths. ────────

func TestGrepDoesNotFollowSymlinksOutsideWorkspace(t *testing.T) {
	svc, ws := newTestService(t)
	secretDir := filepath.Join(ws, "..", "outside")
	_ = os.MkdirAll(secretDir, 0o755)
	secret := filepath.Join(secretDir, "real.txt")
	if err := os.WriteFile(secret, []byte("HARNESS_SECRET_TOKEN\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(ws, "leak.txt")
	if err := os.Symlink(secret, link); err != nil {
		t.Skipf("symlinks unavailable on this filesystem: %v", err)
	}

	out := svc.toolGrep(ws, map[string]any{"pattern": "HARNESS_SECRET_TOKEN"})
	if strings.Contains(out, "leak.txt:") {
		t.Fatalf("grep leaked outside-workspace content through symlink: %s", out)
	}

	glob := svc.toolGlob(ws, map[string]any{"pattern": "**/*.txt"})
	if strings.Contains(glob, "leak.txt") {
		t.Fatalf("glob must not list symlinked entries: %s", glob)
	}
}

// ── P1-2/P1-3: the harness bash tool honors its timeout in wall-clock terms
// and caps its memory buffer. ────────────────────────────────────────────────

func TestToolBashTimeoutBoundsWallClock(t *testing.T) {
	svc, ws := newTestService(t)
	out := svc.toolBash(context.Background(), ws, map[string]any{
		"command":    "sleep 5; echo done",
		"timeout_ms": 500,
	})
	if strings.Contains(out, "done") {
		t.Fatalf("timed-out command must not produce output: %s", out)
	}
	if !strings.Contains(out, "timed out") || !strings.Contains(out, "124") {
		t.Fatalf("timeout must be reported with exit 124: %s", out)
	}
}

func TestToolBashOutputTruncated(t *testing.T) {
	svc, ws := newTestService(t)
	out := svc.toolBash(context.Background(), ws, map[string]any{
		"command":    "head -c 8388608 /dev/zero | tr '\\0' a",
		"timeout_ms": 30000,
	})
	if len(out) > maxToolOutputBytes+512 {
		t.Fatalf("bash tool output not capped: %d bytes", len(out))
	}
	if !strings.Contains(out, "truncated") {
		preview := out
		if len(preview) > 160 {
			preview = preview[len(preview)-160:]
		}
		t.Fatalf("truncation marker missing: %q", preview)
	}
}
