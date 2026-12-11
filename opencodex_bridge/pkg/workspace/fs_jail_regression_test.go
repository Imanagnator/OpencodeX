package workspace

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// ── P1-1: search must not leak content through symlinks that escape the jail ──

func TestSearchDoesNotFollowSymlinksOutsideJail(t *testing.T) {
	s := newTestService(t)
	secret := filepath.Join(s.HomeDir, "..", "outside-secret.txt")
	if err := os.WriteFile(secret, []byte("TOPSECRET-NEEDLE inside\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(s.WorkspaceDir, "leak.txt")
	if err := os.Symlink(secret, link); err != nil {
		t.Skipf("symlinks unavailable on this filesystem: %v", err)
	}

	rec := httptest.NewRecorder()
	s.HandleSearchFiles(rec, getReq("/api/bridge/fs/search?query=TOPSECRET-NEEDLE"))
	if rec.Code != 200 {
		t.Fatalf("search failed: %d %s", rec.Code, rec.Body.String())
	}
	var out struct {
		Hits []SearchHit `json:"hits"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	for _, h := range out.Hits {
		if strings.Contains(h.Snippet, "TOPSECRET-NEEDLE") || strings.Contains(h.Match, "TOPSECRET-NEEDLE") {
			t.Fatalf("search leaked outside-jail content through symlink: %+v", h)
		}
	}
}

// read stays symlink-safe as before (regression guard next to the search fix).
func TestReadRejectsSymlinkEscape(t *testing.T) {
	s := newTestService(t)
	secret := filepath.Join(s.HomeDir, "..", "outside-secret2.txt")
	_ = os.WriteFile(secret, []byte("nope"), 0o644)
	link := filepath.Join(s.WorkspaceDir, "leak2.txt")
	if err := os.Symlink(secret, link); err != nil {
		t.Skipf("symlinks unavailable on this filesystem: %v", err)
	}
	rec := httptest.NewRecorder()
	s.HandleReadFile(rec, getReq("/api/bridge/fs/read?path=leak2.txt"))
	if rec.Code == 200 {
		t.Fatalf("read must refuse symlink escapes, got 200: %s", rec.Body.String())
	}
}

// ── P2-4: extensionless files are searched ───────────────────────────────────

func TestSearchCoversExtensionlessFiles(t *testing.T) {
	s := newTestService(t)
	_ = os.WriteFile(filepath.Join(s.WorkspaceDir, "Makefile"), []byte("build:\n\techo SEARCHABLE_TOKEN\n"), 0o644)
	rec := httptest.NewRecorder()
	s.HandleSearchFiles(rec, getReq("/api/bridge/fs/search?query=SEARCHABLE_TOKEN"))
	var out struct {
		Hits []SearchHit `json:"hits"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	found := false
	for _, h := range out.Hits {
		if filepath.Base(h.Path) == "Makefile" {
			found = true
		}
	}
	if !found {
		t.Fatalf("extensionless Makefile must be content-searched: %+v", out.Hits)
	}
}

// ── P2-3: editor writes preserve the existing file mode ─────────────────────

func TestWritePreservesFileMode(t *testing.T) {
	s := newTestService(t)
	target := filepath.Join(s.WorkspaceDir, "script.sh")
	if err := os.WriteFile(target, []byte("old"), 0o644); err != nil {
		t.Fatal(err)
	}
	body, _ := json.Marshal(WriteRequest{Path: target, Content: "new"})
	rec := httptest.NewRecorder()
	s.HandleWriteFile(rec, postJSON(body))
	if rec.Code != 200 {
		t.Fatalf("write failed: %d %s", rec.Code, rec.Body.String())
	}
	fi, err := os.Stat(target)
	if err != nil {
		t.Fatal(err)
	}
	if fi.Mode().Perm() != 0o644 {
		t.Fatalf("existing 0644 file downgraded to %v", fi.Mode().Perm())
	}
	// New files get 0644, not the 0600 CreateTemp default.
	fresh := filepath.Join(s.WorkspaceDir, "fresh.sh")
	body, _ = json.Marshal(WriteRequest{Path: fresh, Content: "x"})
	rec = httptest.NewRecorder()
	s.HandleWriteFile(rec, postJSON(body))
	if rec.Code != 200 {
		t.Fatalf("write failed: %d %s", rec.Code, rec.Body.String())
	}
	fi, err = os.Stat(fresh)
	if err != nil {
		t.Fatal(err)
	}
	if fi.Mode().Perm() != 0o644 {
		t.Fatalf("new file should be 0644, got %v", fi.Mode().Perm())
	}
}
