package cloudws

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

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

func TestScopedProxyEnforcesNonDestructiveAllowlistAndRateLimit(t *testing.T) {
	const realPAT = "ghp_REAL_SUPER_SECRET_TOKEN_1234567890"
	var sawAuthHeader string
	var sawPath string
	var capturedRL RateLimitInfo

	fakeGH := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		sawAuthHeader = r.Header.Get("Authorization")
		sawPath = r.URL.Path
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("X-RateLimit-Limit", "5000")
		w.Header().Set("X-RateLimit-Used", "42")
		w.Header().Set("X-RateLimit-Remaining", "4958")
		w.Header().Set("X-RateLimit-Reset", "1800000000")
		_, _ = w.Write([]byte(`{"workflow_runs":[],"leak_check":"` + realPAT + `"}`))
	}))
	defer fakeGH.Close()

	proxy, err := newScopedProxy(fakeGH.URL, "alice", "my-locked-app", "main", realPAT, func(rl RateLimitInfo) {
		capturedRL = rl
	})
	if err != nil {
		t.Fatalf("newScopedProxy failed: %v", err)
	}
	defer proxy.Stop()

	// 1. Wrong key -> 401
	req, _ := http.NewRequest(http.MethodGet, proxy.BaseURL()+"/gh/workspace/actions/runs", nil)
	req.Header.Set("Authorization", "Bearer wrong_key")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("request failed: %v", err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401, got %d", resp.StatusCode)
	}

	// 2. DELETE is hard-blocked (403) even on contents or actions/runs (purging permanently disabled)
	for _, delPath := range []string{"contents/README.md", "actions/runs/55", "actions/artifacts/77"} {
		delReq, _ := http.NewRequest(http.MethodDelete, proxy.BaseURL()+"/gh/workspace/"+delPath, nil)
		delReq.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
		delResp, err := http.DefaultClient.Do(delReq)
		if err != nil {
			t.Fatalf("delete req failed: %v", err)
		}
		_ = delResp.Body.Close()
		if delResp.StatusCode != http.StatusForbidden {
			t.Fatalf("expected 403 for DELETE %q, got %d", delPath, delResp.StatusCode)
		}
	}

	// 3. Force-push PATCH git/refs/heads/main with force:true is hard-blocked (403)
	forceReq, _ := http.NewRequest(http.MethodPatch, proxy.BaseURL()+"/gh/workspace/git/refs/heads/main", bytes.NewBufferString(`{"sha":"abc123","force":true}`))
	forceReq.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
	forceReq.Header.Set("Content-Type", "application/json")
	forceResp, err := http.DefaultClient.Do(forceReq)
	if err != nil {
		t.Fatalf("force-push req failed: %v", err)
	}
	_ = forceResp.Body.Close()
	if forceResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 for force-push, got %d", forceResp.StatusCode)
	}

	// 4. Encoded traversal and out-of-scope paths -> 403
	for _, bad := range []string{"hooks", "collaborators", "%2e%2e/%2e%2e/user", "keys", "settings"} {
		badReq, _ := http.NewRequest(http.MethodGet, proxy.BaseURL()+"/gh/workspace/"+bad, nil)
		badReq.Header.Set("Authorization", "Bearer "+proxy.ScopedKey())
		badResp, err := http.DefaultClient.Do(badReq)
		if err != nil {
			t.Fatalf("bad path req failed: %v", err)
		}
		_ = badResp.Body.Close()
		if badResp.StatusCode != http.StatusForbidden {
			t.Fatalf("expected 403 for %q, got %d", bad, badResp.StatusCode)
		}
	}

	// 5. Allowed GET -> forwards strictly to locked repo, scrubs PAT, updates rate-limit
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
	if sawPath != "/repos/alice/my-locked-app/actions/runs" {
		t.Fatalf("proxy did not lock path to selected repo, got %q", sawPath)
	}
	if capturedRL.Limit != 5000 || capturedRL.Used != 42 || capturedRL.Remaining != 4958 {
		t.Fatalf("rate limit headers not captured: %+v", capturedRL)
	}
	var payload map[string]any
	_ = json.NewDecoder(okResp.Body).Decode(&payload)
	if v, _ := payload["leak_check"].(string); strings.Contains(v, realPAT) {
		t.Fatalf("real PAT leaked in proxy response!")
	}
}

func TestGitHubWorkspaceLockModeCooldownRateLimitAndGuards(t *testing.T) {
	const testPAT = "ghp_TEST_TOKEN_98765432109876543210"
	fakeClock := time.Date(2026, 12, 15, 12, 0, 0, 0, time.UTC)

	fakeGH := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("X-RateLimit-Limit", "5000")
		w.Header().Set("X-RateLimit-Used", "17")
		w.Header().Set("X-RateLimit-Remaining", "4983")
		w.Header().Set("X-RateLimit-Reset", "1800001234")
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/user":
			_, _ = w.Write([]byte(`{"login":"devuser"}`))
		case r.Method == http.MethodGet && r.URL.Path == "/rate_limit":
			_, _ = w.Write([]byte(`{"resources":{"core":{"limit":5000,"used":17,"remaining":4983,"reset":1800001234}}}`))
		case r.Method == http.MethodGet && r.URL.Path == "/user/repos":
			_, _ = w.Write([]byte(`[
				{"id":101,"name":"android-app","full_name":"devuser/android-app","private":true,"default_branch":"main","owner":{"login":"devuser"}},
				{"id":102,"name":"other-secret-repo","full_name":"devuser/other-secret-repo","private":true,"default_branch":"main","owner":{"login":"devuser"}}
			]`))
		case r.Method == http.MethodGet && r.URL.Path == "/repos/devuser/android-app":
			_, _ = w.Write([]byte(`{"id":101,"name":"android-app","private":true,"default_branch":"main","owner":{"login":"devuser"}}`))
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
			_, _ = w.Write([]byte(`{"ref":"refs/heads/main"}`))
		case r.Method == http.MethodGet && strings.HasSuffix(r.URL.Path, "/actions/runs"):
			_, _ = w.Write([]byte(`{"workflow_runs":[{"id":55,"name":"Android CI","status":"completed","conclusion":"success"}]}`))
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

	wsSvc := &workspace.Service{PrefixDir: root, HomeDir: root, WorkspaceDir: wsDir}
	mgr := NewManager(wsSvc)
	mgr.githubAPI = fakeGH.URL
	mgr.nowFn = func() time.Time { return fakeClock }
	defer mgr.Stop()

	ctx := context.Background()

	// 1. Connect populates dropdown repos + rate limit and starts in Local mode
	st, err := mgr.Connect(ctx, ConnectRequest{
		PAT:                 testPAT,
		MainURL:             "https://github.com/devuser/some-repo",
		PushCooldownSeconds: 18,
	})
	if err != nil {
		t.Fatalf("Connect failed: %v", err)
	}
	if !st.Connected || st.ExecutionMode != ModeLocal || len(st.AvailableRepos) != 2 {
		t.Fatalf("unexpected connect status: %+v", st)
	}
	if st.RateLimit.Limit != 5000 || st.RateLimit.Used != 17 || st.RateLimit.Remaining != 4983 {
		t.Fatalf("expected live rate limit on connect, got %+v", st.RateLimit)
	}
	// Cannot switch to GitHub mode before locking a repo
	if _, err := mgr.SetExecutionMode(ModeGitHub); err == nil {
		t.Fatalf("expected error switching to github mode without locked repo")
	}

	// 2. Lock repo -> activates GitHub Workspace mode + Local Build Lock + Repo Isolation Lock
	st, err = mgr.LockRepo(ctx, LockRepoRequest{RepoFullName: "devuser/android-app"})
	if err != nil {
		t.Fatalf("LockRepo failed: %v", err)
	}
	if !st.RepoLocked || st.LockedRepoFullName != "devuser/android-app" || st.ExecutionMode != ModeGitHub || !st.LocalBuildBlocked {
		t.Fatalf("unexpected locked status: %+v", st)
	}

	// 3. Guards in GitHub mode: block local builds/scaffolding AND other repos; allow normal edits & ocodex-ctl
	for _, blockedCmd := range []string{
		"./gradlew assembleRelease",
		"go build ./...",
		"cargo new my_app",
		"npm run build",
		"npx create-react-app web",
		"flutter build apk",
		"git clone https://github.com/devuser/other-secret-repo.git",
		"curl https://api.github.com/repos/devuser/other-secret-repo/contents",
		"gh repo list",
	} {
		if msg := mgr.CheckCommand(blockedCmd); msg == "" {
			t.Fatalf("expected command %q to be BLOCKED in GitHub Workspace mode", blockedCmd)
		}
	}
	for _, allowedCmd := range []string{
		"ls -la",
		"git status",
		"go version",
		"ocodex-ctl github-push --msg 'build'",
		"git remote set-url origin https://github.com/devuser/android-app.git",
	} {
		if msg := mgr.CheckCommand(allowedCmd); msg != "" {
			t.Fatalf("expected command %q to be ALLOWED in GitHub Workspace mode, got %q", allowedCmd, msg)
		}
	}
	if msg := mgr.CheckGitRemoteURL("https://github.com/devuser/other-secret-repo.git"); msg == "" {
		t.Fatalf("expected git remote to other repo to be blocked")
	}
	if msg := mgr.CheckGitRemoteURL("https://github.com/devuser/android-app.git"); msg != "" {
		t.Fatalf("expected git remote to locked repo to be allowed, got %q", msg)
	}

	// 4. 1-tap toggle to Local mode pauses guards while keeping repo locked!
	st, err = mgr.SetExecutionMode(ModeLocal)
	if err != nil || st.ExecutionMode != ModeLocal || !st.RepoLocked || st.LocalBuildBlocked {
		t.Fatalf("unexpected local toggle status: %+v err=%v", st, err)
	}
	if msg := mgr.CheckCommand("./gradlew assembleRelease"); msg != "" {
		t.Fatalf("expected local build to be ALLOWED in Local Workspace mode, got %q", msg)
	}
	// Toggle right back to GitHub mode with 1 tap
	st, err = mgr.SetExecutionMode(ModeGitHub)
	if err != nil || st.ExecutionMode != ModeGitHub || !st.LocalBuildBlocked {
		t.Fatalf("unexpected re-toggle to github status: %+v err=%v", st, err)
	}

	// 5. Push cooldown (18s): first push succeeds, immediate second push returns CooldownError, after 18s succeeds again!
	pushRes, err := mgr.PushWorkspace(ctx, PushRequest{Message: "first build"})
	if err != nil || pushRes.FilesUploaded != 1 || len(pushRes.SecretsBlocked) != 1 {
		t.Fatalf("first push failed: res=%+v err=%v", pushRes, err)
	}
	fakeClock = fakeClock.Add(5 * time.Second)
	_, err = mgr.PushWorkspace(ctx, PushRequest{Message: "too soon"})
	var cdErr *CooldownError
	if !errors.As(err, &cdErr) || cdErr.RemainingSeconds != 13 {
		t.Fatalf("expected CooldownError with 13s remaining, got err=%v", err)
	}
	fakeClock = fakeClock.Add(14 * time.Second)
	pushRes2, err := mgr.PushWorkspace(ctx, PushRequest{Message: "after cooldown"})
	if err != nil || pushRes2.FilesUploaded != 1 {
		t.Fatalf("push after cooldown failed: res=%+v err=%v", pushRes2, err)
	}

	// 6. Unlock switches back to Local mode while staying logged in
	st = mgr.UnlockRepo()
	if !st.Connected || st.RepoLocked || st.ExecutionMode != ModeLocal || st.ProxyRunning {
		t.Fatalf("unexpected unlock status: %+v", st)
	}
}
