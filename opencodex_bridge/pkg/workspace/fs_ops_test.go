package workspace

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func newTestService(t *testing.T) *Service {
	t.Helper()
	root := t.TempDir()
	home := filepath.Join(root, "home")
	ws := filepath.Join(home, "workspace")
	if err := os.MkdirAll(ws, 0o755); err != nil {
		t.Fatal(err)
	}
	return &Service{PrefixDir: filepath.Join(root, "usr"), HomeDir: home, WorkspaceDir: ws}
}

func TestJailResolveAllowsInsideHome(t *testing.T) {
	s := newTestService(t)
	p, err := s.jailResolve(filepath.Join(s.WorkspaceDir, "sub/file.txt"))
	if err != nil {
		t.Fatalf("expected inside jail to pass, got %v", err)
	}
	if !strings.HasPrefix(p, filepath.Clean(s.HomeDir)) {
		t.Fatalf("resolved %s is outside home %s", p, s.HomeDir)
	}
}

func TestJailResolveBlocksEscape(t *testing.T) {
	s := newTestService(t)
	for _, attempt := range []string{
		"/etc/passwd",
		"../../../etc/passwd",
		filepath.Join(s.HomeDir, "..", "other"),
	} {
		if _, err := s.jailResolve(attempt); err == nil {
			t.Fatalf("expected escape attempt %q to be blocked", attempt)
		}
	}
}

func TestJailResolveEmptyGoesToWorkspace(t *testing.T) {
	s := newTestService(t)
	p, err := s.jailResolve("")
	if err != nil {
		t.Fatal(err)
	}
	if p != filepath.Clean(s.WorkspaceDir) {
		t.Fatalf("expected workspace dir %s, got %s", s.WorkspaceDir, p)
	}
}

func TestWriteReadDeleteRoundtrip(t *testing.T) {
	s := newTestService(t)
	target := filepath.Join(s.WorkspaceDir, "notes/hello.txt")

	body, _ := json.Marshal(WriteRequest{Path: target, Content: "hello opencodex"})
	rec := httptest.NewRecorder()
	s.HandleWriteFile(rec, postJSON(body))
	if rec.Code != 200 {
		t.Fatalf("write failed: %d %s", rec.Code, rec.Body.String())
	}

	rec = httptest.NewRecorder()
	s.HandleReadFile(rec, getReq("/api/bridge/fs/read?path="+target))
	if rec.Code != 200 {
		t.Fatalf("read failed: %d %s", rec.Code, rec.Body.String())
	}
	var res ReadResult
	if err := json.Unmarshal(rec.Body.Bytes(), &res); err != nil {
		t.Fatal(err)
	}
	if res.Content != "hello opencodex" || res.Encoding != "utf8" || !res.Editable {
		t.Fatalf("unexpected read result: %+v", res)
	}

	rec = httptest.NewRecorder()
	s.HandleDeletePath(rec, postJSON(mustJSON(DeleteRequest{Path: filepath.Join(s.WorkspaceDir, "notes")})))
	if rec.Code != 200 {
		t.Fatalf("delete failed: %d %s", rec.Code, rec.Body.String())
	}
	if _, err := os.Stat(target); !os.IsNotExist(err) {
		t.Fatalf("file still exists after delete")
	}
}

func TestBinaryFileNotEditable(t *testing.T) {
	s := newTestService(t)
	bin := filepath.Join(s.WorkspaceDir, "blob.bin")
	if err := os.WriteFile(bin, []byte{0x00, 0x01, 0xFF, 0x02}, 0o644); err != nil {
		t.Fatal(err)
	}
	rec := httptest.NewRecorder()
	s.HandleReadFile(rec, getReq("/api/bridge/fs/read?path="+bin))
	if rec.Code != 200 {
		t.Fatalf("read failed: %d", rec.Code)
	}
	var res ReadResult
	if err := json.Unmarshal(rec.Body.Bytes(), &res); err != nil {
		t.Fatal(err)
	}
	if res.Editable || res.Encoding != "base64" {
		t.Fatalf("binary file should be base64 + not editable: %+v", res)
	}
	decoded, err := base64.StdEncoding.DecodeString(res.Content)
	if err != nil || len(decoded) != 4 {
		t.Fatalf("base64 payload invalid: %v", err)
	}
}

func TestRenameConflictRejected(t *testing.T) {
	s := newTestService(t)
	a := filepath.Join(s.WorkspaceDir, "a.txt")
	b := filepath.Join(s.WorkspaceDir, "b.txt")
	_ = os.WriteFile(a, []byte("A"), 0o644)
	_ = os.WriteFile(b, []byte("B"), 0o644)
	rec := httptest.NewRecorder()
	s.HandleRenamePath(rec, postJSON(mustJSON(RenameRequest{From: a, To: b})))
	if rec.Code != 409 {
		t.Fatalf("expected 409 on rename conflict, got %d", rec.Code)
	}
}

func TestDeleteProtectedRootRejected(t *testing.T) {
	s := newTestService(t)
	rec := httptest.NewRecorder()
	s.HandleDeletePath(rec, postJSON(mustJSON(DeleteRequest{Path: s.WorkspaceDir})))
	if rec.Code != 400 {
		t.Fatalf("workspace root delete must be refused, got %d", rec.Code)
	}
}

func TestSearchFindsNamesAndContents(t *testing.T) {
	s := newTestService(t)
	_ = os.MkdirAll(filepath.Join(s.WorkspaceDir, "src", "node_modules"), 0o755)
	_ = os.WriteFile(filepath.Join(s.WorkspaceDir, "src", "main.kt"), []byte("fun main() {\n  val needleToken = 1\n}\n"), 0o644)
	_ = os.WriteFile(filepath.Join(s.WorkspaceDir, "src", "needle_helper.py"), []byte("# helper\n"), 0o644)
	_ = os.WriteFile(filepath.Join(s.WorkspaceDir, "src", "node_modules", "needle.js"), []byte("needle"), 0o644)

	rec := httptest.NewRecorder()
	s.HandleSearchFiles(rec, getReq("/api/bridge/fs/search?query=needle"))
	if rec.Code != 200 {
		t.Fatalf("search failed: %d %s", rec.Code, rec.Body.String())
	}
	var out struct {
		Hits []SearchHit `json:"hits"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	paths := map[string]bool{}
	for _, h := range out.Hits {
		paths[h.Path] = true
	}
	if !paths[filepath.Join(s.WorkspaceDir, "src", "needle_helper.py")] {
		t.Fatalf("name match missing: %+v", out.Hits)
	}
	if !paths[filepath.Join(s.WorkspaceDir, "src", "main.kt")] {
		t.Fatalf("content match missing: %+v", out.Hits)
	}
	if paths[filepath.Join(s.WorkspaceDir, "src", "node_modules", "needle.js")] {
		t.Fatalf("node_modules must be skipped: %+v", out.Hits)
	}
}

func TestUploadIngest(t *testing.T) {
	s := newTestService(t)
	payload := base64.StdEncoding.EncodeToString([]byte("PNGDATA"))
	rec := httptest.NewRecorder()
	s.HandleUploadFile(rec, postJSON(mustJSON(UploadRequest{
		Path:   filepath.Join(s.WorkspaceDir, "attachments", "photo.png"),
		Base64: payload,
	})))
	if rec.Code != 200 {
		t.Fatalf("upload failed: %d %s", rec.Code, rec.Body.String())
	}
	raw, err := os.ReadFile(filepath.Join(s.WorkspaceDir, "attachments", "photo.png"))
	if err != nil || string(raw) != "PNGDATA" {
		t.Fatalf("uploaded file wrong: %v %q", err, raw)
	}
}

func postJSON(body []byte) *http.Request {
	req := httptest.NewRequest("POST", "/api/bridge/fs/write", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	return req
}

func getReq(url string) *http.Request {
	return httptest.NewRequest("GET", url, nil)
}

func mustJSON(v interface{}) []byte {
	b, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	return b
}
