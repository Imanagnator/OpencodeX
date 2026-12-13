package cloudws

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"opencodex-bridge/pkg/workspace"
)

func TestNormalizeGitHubOwnerStripsRepoSuffix(t *testing.T) {
	cases := []struct {
		in        string
		wantOwner string
		wantURL   string
	}{
		{"https://github.com/Imanagnator", "Imanagnator", "https://github.com/Imanagnator"},
		{"github.com/Imanagnator", "Imanagnator", "https://github.com/Imanagnator"},
		{"https://github.com/Imanagnator/OpencodeX", "Imanagnator", "https://github.com/Imanagnator"},
		{"github.com/Imanagnator/abcd.git", "Imanagnator", "https://github.com/Imanagnator"},
		{"https://github.com/Imanagnator/abcd/tree/main", "Imanagnator", "https://github.com/Imanagnator"},
		{"Imanagnator", "Imanagnator", "https://github.com/Imanagnator"},
	}
	for _, tc := range cases {
		owner, urlStr, err := NormalizeGitHubOwner(tc.in)
		if err != nil {
			t.Fatalf("NormalizeGitHubOwner(%q) unexpected error: %v", tc.in, err)
		}
		if owner != tc.wantOwner || urlStr != tc.wantURL {
			t.Fatalf("NormalizeGitHubOwner(%q) = (%q, %q), want (%q, %q)", tc.in, owner, urlStr, tc.wantOwner, tc.wantURL)
		}
	}
}

func TestScopedProxyEnforcesKeyAndAllowlist(t *testing.T) {
	const realPAT = "ghp_REAL_SUPER_SECRET_TOKEN_1234567890"
	var sawAuthHeader string
	var sawPath string

	fakeGH := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		sawAuthHeader = r.Header.Get("Authorization")
		sawPath = r.URL.Path
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"workflow_runs":[],"leak_check":"` + realPAT + `"}`))
	}))
	defer fakeGH.Close()

	proxy, err := newScopedProxy(fakeGH.URL, "alice", "ocx-cw-abcdef123456", realPAT)
	if err != nil {
		t.Fatalf("newScopedProxy failed: %v", err)
	}
	defer proxy.Stop()

	if proxy.Port() < 1024 || proxy.Port() > 65535 {
		t.Fatalf("unexpected proxy port: %d", proxy.Port())
	}

	// 1. Missing/wrong key -> 401
	req, _ := http.NewRequest(http.MethodGet, proxy.BaseURL()+"/gh/workspace/actions/runs", nil)
	req.Header.Set("Authorization", "Bearer wrong_key")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("request failed: %v", err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for wrong key, got %d", resp.StatusCode)
	}

	// 2. Disallowed path (e.g. trying to delete repo, access settings/hooks, or encoded traversal) -> 403
	for _, bad := range []string{"hooks", "collaborators", "%2e%2e/%2e%2e/user", "keys", "settings"} {
		badReq, _ := http.NewRequest(http.MethodGet, proxy.BaseURL()+"/gh/workspace/"+bad, nil)
		badReq.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
		badResp, err := http.DefaultClient.Do(badReq)
		if err != nil {
			t.Fatalf("bad path req failed: %v", err)
		}
		_ = badResp.Body.Close()
		if badResp.StatusCode != http.StatusForbidden {
			t.Fatalf("expected 403 for disallowed path %q, got %d", bad, badResp.StatusCode)
		}
	}
	// Raw dot-segment traversal is rejected either by ServeMux (404) or by the proxy guard (403).
	rawTravReq, _ := http.NewRequest(http.MethodGet, proxy.BaseURL()+"/gh/workspace/../../user", nil)
	rawTravReq.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
	rawTravResp, err := http.DefaultClient.Do(rawTravReq)
	if err != nil {
		t.Fatalf("raw traversal req failed: %v", err)
	}
	_ = rawTravResp.Body.Close()
	if rawTravResp.StatusCode != http.StatusForbidden && rawTravResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 403 or 404 for raw traversal, got %d", rawTravResp.StatusCode)
	}

	// 3. Allowed path with valid local scoped key -> forwards with real PAT to bound repo ONLY, scrubs PAT from response
	okReq, _ := http.NewRequest(http.MethodGet, proxy.BaseURL()+"/gh/workspace/actions/runs", nil)
	okReq.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
	okResp, err := http.DefaultClient.Do(okReq)
	if err != nil {
		t.Fatalf("ok req failed: %v", err)
	}
	defer okResp.Body.Close()
	if okResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200, got %d", okResp.StatusCode)
	}
	if sawAuthHeader != "Bearer "+realPAT {
		t.Fatalf("proxy did not inject real PAT upstream")
	}
	if sawPath != "/repos/alice/ocx-cw-abcdef123456/actions/runs" {
		t.Fatalf("proxy did not lock path to bound repo, got %q", sawPath)
	}
	var payload map[string]any
	_ = json.NewDecoder(okResp.Body).Decode(&payload)
	if v, _ := payload["leak_check"].(string); strings.Contains(v, realPAT) {
		t.Fatalf("real PAT leaked in proxy response!")
	}
}

func TestCloudWorkspaceConnectFindOrCreatePushAndClean(t *testing.T) {
	const testPAT = "ghp_TEST_TOKEN_98765432109876543210"
	createdRepoName := ""
	orphanForceUpdated := false
	deletedRunCount := 0

	fakeGH := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/user":
			_, _ = w.Write([]byte(`{"login":"devuser"}`))
		case r.Method == http.MethodGet && r.URL.Path == "/user/repos":
			if createdRepoName == "" {
				_, _ = w.Write([]byte(`[]`))
			} else {
				_, _ = w.Write([]byte(`[{"id":777,"name":"` + createdRepoName + `","private":false,"description":"[ocx-cloud-workspace] Managed","owner":{"login":"devuser"}}]`))
			}
		case r.Method == http.MethodPost && r.URL.Path == "/user/repos":
			var body map[string]any
			_ = json.NewDecoder(r.Body).Decode(&body)
			createdRepoName, _ = body["name"].(string)
			w.WriteHeader(http.StatusCreated)
			_, _ = w.Write([]byte(`{"id":777,"name":"` + createdRepoName + `"}`))
		case r.Method == http.MethodPut && strings.HasSuffix(r.URL.Path, "/topics"):
			_, _ = w.Write([]byte(`{"names":["opencodex-cloud-workspace"]}`))
		case r.Method == http.MethodGet && strings.HasSuffix(r.URL.Path, "/git/ref/heads/main"):
			_, _ = w.Write([]byte(`{"object":{"sha":"aaa111"}}`))
		case r.Method == http.MethodPost && strings.HasSuffix(r.URL.Path, "/git/blobs"):
			w.WriteHeader(http.StatusCreated)
			_, _ = w.Write([]byte(`{"sha":"blob123"}`))
		case r.Method == http.MethodPost && strings.HasSuffix(r.URL.Path, "/git/trees"):
			w.WriteHeader(http.StatusCreated)
			_, _ = w.Write([]byte(`{"sha":"tree123"}`))
		case r.Method == http.MethodPost && strings.HasSuffix(r.URL.Path, "/git/commits"):
			w.WriteHeader(http.StatusCreated)
			_, _ = w.Write([]byte(`{"sha":"commit999"}`))
		case r.Method == http.MethodPatch && strings.HasSuffix(r.URL.Path, "/git/refs/heads/main"):
			var body map[string]any
			_ = json.NewDecoder(r.Body).Decode(&body)
			if f, _ := body["force"].(bool); f {
				orphanForceUpdated = true
			}
			_, _ = w.Write([]byte(`{"ref":"refs/heads/main"}`))
		case r.Method == http.MethodGet && strings.HasSuffix(r.URL.Path, "/actions/runs"):
			_, _ = w.Write([]byte(`{"workflow_runs":[{"id":55,"name":"Build","status":"completed","conclusion":"success"}]}`))
		case r.Method == http.MethodDelete && strings.Contains(r.URL.Path, "/actions/runs/"):
			deletedRunCount++
			w.WriteHeader(http.StatusNoContent)
		default:
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{}`))
		}
	}))
	defer fakeGH.Close()

	root := t.TempDir()
	wsDir := filepath.Join(root, "workspace")
	_ = os.MkdirAll(wsDir, 0o755)
	_ = os.WriteFile(filepath.Join(wsDir, "main.go"), []byte("package main\nfunc main(){}\n"), 0o644)
	_ = os.WriteFile(filepath.Join(wsDir, ".env"), []byte("API_KEY=secret\n"), 0o644)
	_ = os.WriteFile(filepath.Join(wsDir, "leak.txt"), []byte("token="+testPAT+"\n"), 0o644)

	wsSvc := &workspace.Service{PrefixDir: root, HomeDir: root, WorkspaceDir: wsDir}
	mgr := NewManager(wsSvc)
	mgr.githubAPI = fakeGH.URL
	defer mgr.Stop()

	ctx := context.Background()
	st, err := mgr.Connect(ctx, ConnectRequest{
		PAT:     testPAT,
		MainURL: "https://github.com/devuser/some-other-repo",
	})
	if err != nil {
		t.Fatalf("Connect failed: %v", err)
	}
	if !st.Connected || st.GithubLogin != "devuser" || st.AccountURL != "https://github.com/devuser" {
		t.Fatalf("unexpected connect status: %+v", st)
	}

	st, err = mgr.CreateOrFindWorkspace(ctx, CreateRequest{Visibility: "public"})
	if err != nil {
		t.Fatalf("CreateOrFindWorkspace failed: %v", err)
	}
	if !st.WorkspaceCreated || !st.ProxyRunning || st.ProxyPort <= 0 || !strings.HasPrefix(st.WorkspaceID, "CW-") {
		t.Fatalf("unexpected workspace status: %+v", st)
	}
	// Verify raw random repo name is NEVER leaked in Status JSON
	rawStatus, _ := json.Marshal(st)
	if createdRepoName != "" && strings.Contains(string(rawStatus), createdRepoName) {
		t.Fatalf("raw workspace repo name leaked in Status JSON: %s", string(rawStatus))
	}

	// Push must upload main.go and block .env + leak.txt
	pushRes, err := mgr.PushWorkspace(ctx, PushRequest{Message: "test sync"})
	if err != nil {
		t.Fatalf("PushWorkspace failed: %v", err)
	}
	if pushRes.FilesUploaded != 1 || len(pushRes.SecretsBlocked) != 2 {
		t.Fatalf("expected 1 uploaded and 2 secrets blocked, got %+v", pushRes)
	}

	// Clean must force-update orphan commit and delete completed runs while keeping workspace connected!
	cleanRes, err := mgr.CleanWorkspaceRepo(ctx, CleanRequest{})
	if err != nil {
		t.Fatalf("CleanWorkspaceRepo failed: %v", err)
	}
	if !orphanForceUpdated || cleanRes.RunsDeleted != 1 || !mgr.Status().WorkspaceCreated {
		t.Fatalf("clean did not purge contents/runs cleanly while keeping workspace connected: %+v", cleanRes)
	}

	// Logout + re-login must re-discover the existing workspace repo without creating a second one!
	firstRepo := createdRepoName
	mgr.Disconnect()
	_, err = mgr.Connect(ctx, ConnectRequest{PAT: testPAT, MainURL: "github.com/devuser"})
	if err != nil {
		t.Fatalf("Re-Connect failed: %v", err)
	}
	st2, err := mgr.CreateOrFindWorkspace(ctx, CreateRequest{})
	if err != nil || !st2.WorkspaceCreated || createdRepoName != firstRepo {
		t.Fatalf("re-login did not find existing workspace repo: created=%q first=%q err=%v", createdRepoName, firstRepo, err)
	}
}
