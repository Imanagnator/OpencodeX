package workspace

import (
        "encoding/json"
        "net/http/httptest"
        "os"
        "path/filepath"
        "strings"
        "testing"
)

// ── v4.5.4 P2-4: over-limit timeouts are rejected, never silently clamped ────

func TestExecOverLimitTimeoutRejected(t *testing.T) {
        s := newTestService(t)
        body, _ := json.Marshal(ExecRequest{Command: "sleep 1", TimeoutMs: 200_000})
        rec := httptest.NewRecorder()
        s.HandleExec(rec, postJSON(body))
        if rec.Code != 400 {
                t.Fatalf("timeoutMs 200000 must be rejected with 400, got %d: %s", rec.Code, rec.Body.String())
        }
        if !strings.Contains(rec.Body.String(), "exceeds") {
                t.Fatalf("error must name the cap problem: %s", rec.Body.String())
        }
}

func TestExecBoundaryTimeoutAccepted(t *testing.T) {
        s := newTestService(t)
        // Exactly at the cap must still work (no rejection).
        body, _ := json.Marshal(ExecRequest{Command: "echo ok", TimeoutMs: 120_000})
        rec := httptest.NewRecorder()
        s.HandleExec(rec, postJSON(body))
        if rec.Code != 200 {
                t.Fatalf("timeoutMs == cap must be accepted, got %d: %s", rec.Code, rec.Body.String())
        }
        var res ExecResponse
        if err := json.Unmarshal(rec.Body.Bytes(), &res); err != nil {
                t.Fatal(err)
        }
        if !strings.Contains(res.Output, "ok") {
                t.Fatalf("command must run: %q", res.Output)
        }
}

// ── v4.5.4 P2-4 (git): clone timeout rejects over-limit values ───────────────

func TestGitCloneOverLimitTimeoutRejected(t *testing.T) {
        s := newTestService(t)
        body, _ := json.Marshal(CloneRequest{URL: "https://example.invalid/x.git", TimeoutMs: 1_800_000})
        rec := httptest.NewRecorder()
        s.HandleGitClone(rec, postJSON(body))
        if rec.Code != 400 {
                t.Fatalf("clone timeoutMs 1800000 must be rejected with 400, got %d: %s", rec.Code, rec.Body.String())
        }
        if !strings.Contains(rec.Body.String(), "exceeds") {
                t.Fatalf("error must name the cap problem: %s", rec.Body.String())
        }
}

// ── v4.5.4 incident 3.2: package-install preflight ───────────────────────────

func TestLooksLikePackageInstall(t *testing.T) {
        positive := []string{
                "apt-get install -y figlet",
                "apt install jq",
                "pkg install openssl",
                "pkg i vim",
                "npm install left-pad",
                "npm i left-pad",
                "pip3 install requests",
                "cargo add serde",
                "/usr/bin/apt-get upgrade -y",
                "dpkg -i foo.deb",
        }
        for _, cmd := range positive {
                if !looksLikePackageInstall(cmd) {
                        t.Fatalf("must detect package install: %q", cmd)
                }
        }
        negative := []string{
                "echo hello",
                "ls -la",
                "apt list --installed",
                "pkg search jq",
                "cat README.md",
                "git status",
                "node server.js",
                "pip --version",
        }
        for _, cmd := range negative {
                if looksLikePackageInstall(cmd) {
                        t.Fatalf("must NOT detect package install: %q", cmd)
                }
        }
}

func TestPackageInstallPreflightRefusesLowMemory(t *testing.T) {
        origMem := memAvailableBytes
        origDisk := diskFreeBytes
        defer func() { memAvailableBytes = origMem; diskFreeBytes = origDisk }()

        memAvailableBytes = func() int64 { return 400 << 20 } // below 800 MB floor
        diskFreeBytes = func(string) int64 { return 10 << 30 }

        reason := packageInstallPreflight("apt-get install -y figlet", "/tmp")
        if reason == "" || !strings.Contains(reason, "RAM") {
                t.Fatalf("low memory must refuse the install, got %q", reason)
        }
        // Normal commands are never blocked, whatever the memory situation.
        if reason := packageInstallPreflight("echo hi", "/tmp"); reason != "" {
                t.Fatalf("normal command must never be refused, got %q", reason)
        }
}

func TestPackageInstallPreflightRefusesLowDisk(t *testing.T) {
        origMem := memAvailableBytes
        origDisk := diskFreeBytes
        defer func() { memAvailableBytes = origMem; diskFreeBytes = origDisk }()

        memAvailableBytes = func() int64 { return 4 << 30 } // plenty of RAM
        diskFreeBytes = func(string) int64 { return 100 << 20 }

        reason := packageInstallPreflight("pkg install openssl", "/tmp")
        if reason == "" || !strings.Contains(reason, "disk") {
                t.Fatalf("low disk must refuse the install, got %q", reason)
        }
}

func TestPackageInstallPreflightPassesWhenResourcesFine(t *testing.T) {
        origMem := memAvailableBytes
        origDisk := diskFreeBytes
        defer func() { memAvailableBytes = origMem; diskFreeBytes = origDisk }()

        memAvailableBytes = func() int64 { return 4 << 30 }
        diskFreeBytes = func(string) int64 { return 10 << 30 }

        if reason := packageInstallPreflight("apt-get install -y figlet", "/tmp"); reason != "" {
                t.Fatalf("healthy device must allow the install, got %q", reason)
        }
}

func TestExecPackageInstallUnderPressureReturns400(t *testing.T) {
        origMem := memAvailableBytes
        origDisk := diskFreeBytes
        defer func() { memAvailableBytes = origMem; diskFreeBytes = origDisk }()

        memAvailableBytes = func() int64 { return 100 << 20 }
        diskFreeBytes = func(string) int64 { return 10 << 30 }

        s := newTestService(t)
        body, _ := json.Marshal(ExecRequest{Command: "apt-get install -y jadx", TimeoutMs: 5000})
        rec := httptest.NewRecorder()
        s.HandleExec(rec, postJSON(body))
        if rec.Code != 400 {
                t.Fatalf("package install under memory pressure must be 400, got %d: %s", rec.Code, rec.Body.String())
        }
        if !strings.Contains(rec.Body.String(), "refusing package install") {
                t.Fatalf("refusal must be actionable: %s", rec.Body.String())
        }
}

// ── v4.5.4 P2-4 (search): includeHidden + multiple hits per file ─────────────

func newSearchFixture(t *testing.T) *Service {
        t.Helper()
        s := newTestService(t)
        hiddenDir := filepath.Join(s.WorkspaceDir, "_srch", ".github", "workflows")
        if err := os.MkdirAll(hiddenDir, 0o755); err != nil {
                t.Fatal(err)
        }
        if err := os.WriteFile(filepath.Join(hiddenDir, "ci.yml"), []byte("secret: TOKEN\ndup TOKEN again TOKEN\n"), 0o644); err != nil {
                t.Fatal(err)
        }
        visible := filepath.Join(s.WorkspaceDir, "_srch", "visible.txt")
        if err := os.WriteFile(visible, []byte("TOKEN one\nTOKEN two\nTOKEN three\nTOKEN four\n"), 0o644); err != nil {
                t.Fatal(err)
        }
        return s
}

func searchRequest(t *testing.T, s *Service, includeHidden *bool) map[string]interface{} {
        t.Helper()
        body, _ := json.Marshal(SearchRequest{Query: "TOKEN", Dir: "_srch", MaxResults: 200, IncludeHidden: includeHidden})
        rec := httptest.NewRecorder()
        s.HandleSearchFiles(rec, postJSON(body))
        if rec.Code != 200 {
                t.Fatalf("search failed: %d %s", rec.Code, rec.Body.String())
        }
        var res map[string]interface{}
        if err := json.Unmarshal(rec.Body.Bytes(), &res); err != nil {
                t.Fatal(err)
        }
        return res
}

func boolPtr(v bool) *bool { return &v }

func hitPaths(res map[string]interface{}) []string {
        hits := res["hits"].([]interface{})
        paths := make([]string, 0, len(hits))
        for _, h := range hits {
                paths = append(paths, h.(map[string]interface{})["path"].(string))
        }
        return paths
}

// v4.6.0: the DEFAULT (no includeHidden field at all) must surface hidden
// directories — .github/.vscode were invisible before and hid real files.
func TestSearchDefaultIncludesHidden(t *testing.T) {
        s := newSearchFixture(t)
        res := searchRequest(t, s, nil)
        found := false
        for _, p := range hitPaths(res) {
                if strings.Contains(p, ".github") {
                        found = true
                }
        }
        if !found {
                t.Fatalf("default search must surface .github files, got %v", res)
        }
}

func TestSearchExplicitFalseSkipsHidden(t *testing.T) {
        s := newSearchFixture(t)
        res := searchRequest(t, s, boolPtr(false))
        for _, h := range hitPaths(res) {
                if strings.Contains(h, ".github") {
                        t.Fatalf("explicit includeHidden=false must skip hidden dirs: %v", res)
                }
        }
}

func TestSearchIncludeHiddenFindsWorkflows(t *testing.T) {
        s := newSearchFixture(t)
        res := searchRequest(t, s, boolPtr(true))
        foundHidden := false
        for _, h := range hitPaths(res) {
                if strings.Contains(h, ".github") {
                        foundHidden = true
                }
        }
        if !foundHidden {
                t.Fatalf("includeHidden=true must surface .github files, got %v", res)
        }
}

func TestSearchMultipleHitsPerFile(t *testing.T) {
        s := newSearchFixture(t)
        res := searchRequest(t, s, boolPtr(false))
        hits := res["hits"].([]interface{})
        countForVisible := 0
        for _, h := range hits {
                if strings.HasSuffix(h.(map[string]interface{})["path"].(string), "visible.txt") {
                        countForVisible++
                }
        }
        // visible.txt has 4 occurrences; the cap is maxHitsPerFile=3.
        if countForVisible != maxHitsPerFile {
                t.Fatalf("expected %d hits for visible.txt (was: one per file), got %d", maxHitsPerFile, countForVisible)
        }
}
