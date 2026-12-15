package main

import (
        "context"
        "crypto/rand"
        "crypto/subtle"
        "encoding/hex"
        "encoding/json"
        "flag"
        "fmt"
        "net"
        "net/http"
        "os"
        "os/signal"
        "path/filepath"
        "strconv"
        "strings"
        "syscall"
        "time"

        _ "opencodex-bridge/pkg/androidcerts"
        _ "opencodex-bridge/pkg/androiddns"
        "opencodex-bridge/pkg/cloudws"
        "opencodex-bridge/pkg/harness"
        "opencodex-bridge/pkg/opencode"
        "opencodex-bridge/pkg/relocate"
        "opencodex-bridge/pkg/swarm"
        "opencodex-bridge/pkg/workspace"
)

// bridgeVersion is the single version constant for the Go bridge binary.
// scripts/build_bridge.sh injects the value from version.properties via
// -ldflags "-X main.bridgeVersion=..." so the bridge can never drift from the
// app version again (P3-1). The default keeps `go build`/`go test` working
// without the flag; CI always passes the real version.
var bridgeVersion = "5.3.0"

func main() {
        if len(os.Args) > 1 {
                switch os.Args[1] {
                case "relocate-debs":
                        os.Exit(relocate.MainDebs(os.Args[2:], os.Stdin, os.Stdout, os.Stderr))
                case "patch-prefix":
                        os.Exit(relocate.MainPatchPrefix(os.Args[2:], os.Stdout, os.Stderr))
                case "extract-tbz2":
                        os.Exit(runExtractTbz2(os.Args[2:]))
                case "version", "--version":
                        fmt.Printf("opencodex-bridge %s (%s)\n", bridgeVersion, relocate.Capability)
                        return
                case "ctl":
                        os.Exit(runCtlCLI(os.Args[2:]))
                case "serve":
                        os.Exit(runServer(os.Args[2:]))
                }
        }
        os.Exit(runServer(os.Args[1:]))
}

func runServer(args []string) int {
        fs := flag.NewFlagSet("serve", flag.ContinueOnError)
        port := fs.Int("port", 1244, "loopback HTTP port")
        token := fs.String("token", os.Getenv("BRIDGE_AUTH_TOKEN"), "bearer authentication token")
        prefix := fs.String("prefix", os.Getenv("PREFIX"), "relocated Termux $PREFIX directory")
        home := fs.String("home", os.Getenv("HOME"), "app-private $HOME directory")
        wsDir := fs.String("workspace", "", "active workspace directory")
        opencodeBin := fs.String("opencode-bin", "", "optional explicit opencode binary path")
        autoStart := fs.Bool("autostart", true, "automatically start opencode serve when binary is present")
        if err := fs.Parse(args); err != nil {
                return 2
        }

        if *home == "" {
                *home = "/data/data/dev.ocodex/files/home"
        }
        if *prefix == "" {
                *prefix = filepath.Join(filepath.Dir(*home), "usr")
        }
        if *wsDir == "" {
                *wsDir = filepath.Join(*home, "workspace")
        }
        _ = os.MkdirAll(*home, 0o755)
        _ = os.MkdirAll(*wsDir, 0o755)

        wsSvc := &workspace.Service{
                PrefixDir:    *prefix,
                HomeDir:      *home,
                WorkspaceDir: *wsDir,
        }
        controlHub := workspace.NewControlHub(wsSvc)
        swarmEng := swarm.NewEngine(wsSvc, controlHub)
        controlHub.OnJobFinished = swarmEng.OnBackgroundJobFinished
        swarmEng.Start()
        cloudMgr := cloudws.NewManager(wsSvc)
        wsSvc.CommandGuard = cloudMgr.CheckCommand
        wsSvc.GitRemoteGuard = cloudMgr.CheckGitRemoteURL
        harnessSvc := &harness.Service{Workspace: wsSvc, Control: controlHub, Swarm: swarmEng, Cloud: cloudMgr}

        // Scoped control token passed to child tools (`ocodex-ctl`) so OpenCode
        // can request app-close, Agent Clock, and background jobs WITHOUT ever
        // receiving BRIDGE_AUTH_TOKEN (which stays scrubbed per v4.5.3 P1-6).
        ctrlTokBytes := make([]byte, 24)
        _, _ = rand.Read(ctrlTokBytes)
        controlToken := hex.EncodeToString(ctrlTokBytes)
        _ = os.Setenv("OCODEX_CONTROL_TOKEN", controlToken)
        _ = os.Setenv("OCODEX_BRIDGE_PORT", strconv.Itoa(*port))

        mgr := opencode.NewManager(*prefix, *home, *wsDir, *opencodeBin)

        startedAt := time.Now()
        authToken := strings.TrimSpace(*token)

        mux := http.NewServeMux()

        // Unauthenticated liveness probe (loopback only).
        // v4.6.0: this endpoint must not fingerprint the runtime at all — it
        // returns ONLY the constant {ok:true}. Even `opencode.running` was a
        // fingerprint (it told an unauthenticated local caller whether the
        // engine had finished booting). Version, uptime, ports and internals
        // live behind auth on /api/bridge/status. The boot loop in
        // OpenCodeEngineManager.waitForOpenCodeViaBridge reads running+port
        // from the AUTHENTICATED /api/bridge/status endpoint (Bearer token);
        // waitForBridgeHealth reads only "ok" from here.
        mux.HandleFunc("/api/bridge/health", func(w http.ResponseWriter, r *http.Request) {
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "ok": true,
                })
        })

        // P2-5: unknown /api/bridge/* routes used to fall through to the OpenCode
        // proxy and answer with an empty/chunked 404 from upstream, which made
        // API exploration confusing. ServeMux gives this subtree pattern priority
        // over the wider /api/ proxy without affecting the concrete routes above.
        mux.HandleFunc("/api/bridge/", func(w http.ResponseWriter, r *http.Request) {
                writeJSON(w, http.StatusNotFound, map[string]string{
                        "error": "unknown bridge route: " + r.URL.Path,
                })
        })

        // v4.5.4 (P2-6): Bearer header ONLY. The `?token=` query-param fallback
        // is gone — tokens in URLs leak into logs, history and referrers.
        // bearerTokenMatches is extracted so the auth contract is unit-tested.
        requireAuth := func(next http.HandlerFunc) http.HandlerFunc {
                return func(w http.ResponseWriter, r *http.Request) {
                        if authToken != "" &&
                                !bearerTokenMatches(r.Header.Get("Authorization"), authToken) {
                                writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "unauthorized bridge token"})
                                return
                        }
                        next(w, r)
                }
        }

        // Accepts either the primary bridge auth token (Android app) OR the
        // scoped OCODEX_CONTROL_TOKEN (OpenCode CLI helper `ocodex-ctl`).
        requireAuthOrControl := func(next http.HandlerFunc) http.HandlerFunc {
                return func(w http.ResponseWriter, r *http.Request) {
                        if authToken != "" {
                                hdr := r.Header.Get("Authorization")
                                if !bearerTokenMatches(hdr, authToken) && !bearerTokenMatches(hdr, controlToken) {
                                        writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "unauthorized control token"})
                                        return
                                }
                        }
                        next(w, r)
                }
        }

        mux.HandleFunc("/api/bridge/status", requireAuth(func(w http.ResponseWriter, r *http.Request) {
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "version":   bridgeVersion,
                        "prefix":    *prefix,
                        "home":      *home,
                        "workspace": *wsDir,
                        "uptimeMs":  time.Since(startedAt).Milliseconds(),
                        "opencode":  mgr.Status(true),
                })
        }))

        mux.HandleFunc("/api/bridge/opencode/start", requireAuth(func(w http.ResponseWriter, r *http.Request) {
                if r.Method != http.MethodPost {
                        writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                        return
                }
                if err := mgr.Start(r.Context()); err != nil {
                        writeJSON(w, http.StatusServiceUnavailable, map[string]interface{}{
                                "ok":       false,
                                "error":    err.Error(),
                                "opencode": mgr.Status(true),
                        })
                        return
                }
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "ok":       true,
                        "opencode": mgr.Status(false),
                })
        }))

        mux.HandleFunc("/api/bridge/opencode/stop", requireAuth(func(w http.ResponseWriter, r *http.Request) {
                if r.Method != http.MethodPost {
                        writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                        return
                }
                mgr.Stop()
                writeJSON(w, http.StatusOK, map[string]interface{}{"ok": true})
        }))

        mux.HandleFunc("/api/bridge/opencode/restart", requireAuth(func(w http.ResponseWriter, r *http.Request) {
                if r.Method != http.MethodPost {
                        writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                        return
                }
                if err := mgr.Restart(r.Context()); err != nil {
                        writeJSON(w, http.StatusServiceUnavailable, map[string]interface{}{
                                "ok":       false,
                                "error":    err.Error(),
                                "opencode": mgr.Status(true),
                        })
                        return
                }
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "ok":       true,
                        "opencode": mgr.Status(false),
                })
        }))

        mux.HandleFunc("/api/bridge/files", requireAuth(wsSvc.HandleListFiles))
        mux.HandleFunc("/api/bridge/exec", requireAuth(wsSvc.HandleExec))

        // Filesystem tool endpoints (jail-resolved inside the app-private home)
        mux.HandleFunc("/api/bridge/fs/read", requireAuth(wsSvc.HandleReadFile))
        mux.HandleFunc("/api/bridge/fs/write", requireAuth(wsSvc.HandleWriteFile))
        mux.HandleFunc("/api/bridge/fs/mkdir", requireAuth(wsSvc.HandleMkdir))
        mux.HandleFunc("/api/bridge/fs/delete", requireAuth(wsSvc.HandleDeletePath))
        mux.HandleFunc("/api/bridge/fs/rename", requireAuth(wsSvc.HandleRenamePath))
        mux.HandleFunc("/api/bridge/fs/search", requireAuth(wsSvc.HandleSearchFiles))
        mux.HandleFunc("/api/bridge/fs/upload", requireAuth(wsSvc.HandleUploadFile))
        mux.HandleFunc("/api/bridge/fs/raw", requireAuth(wsSvc.HandleRawFile))
        mux.HandleFunc("/api/bridge/fs/zip", requireAuth(wsSvc.HandleZipDownload))

        // v4.7.0: AI app-control, Agent Clock & local background job endpoints
        mux.HandleFunc("/api/bridge/control/request", requireAuthOrControl(controlHub.HandleControlRequest))
        mux.HandleFunc("/api/bridge/control/events", requireAuth(controlHub.HandleControlEvents))
        mux.HandleFunc("/api/bridge/control/pending", requireAuth(controlHub.HandleControlPending))
        mux.HandleFunc("/api/bridge/jobs/start", requireAuthOrControl(controlHub.HandleJobsStart))
        mux.HandleFunc("/api/bridge/jobs", requireAuthOrControl(controlHub.HandleJobsList))
        mux.HandleFunc("/api/bridge/jobs/kill", requireAuthOrControl(controlHub.HandleJobsKill))

        // v5.0.0: Agent Swarm Engine (multi-bot workers, self-healing retries, DO/DON'T Playbook & Field Notes)
        mux.HandleFunc("/api/bridge/swarm/state", requireAuthOrControl(swarmEng.HandleState))
        mux.HandleFunc("/api/bridge/swarm/tasks", requireAuthOrControl(swarmEng.HandleDispatchTask))
        mux.HandleFunc("/api/bridge/swarm/tasks/cancel", requireAuth(swarmEng.HandleCancelTask))
        mux.HandleFunc("/api/bridge/swarm/tasks/retry", requireAuth(swarmEng.HandleRetryTask))
        mux.HandleFunc("/api/bridge/swarm/tasks/delete", requireAuth(swarmEng.HandleDeleteTask))
        mux.HandleFunc("/api/bridge/swarm/learn", requireAuthOrControl(swarmEng.HandleLearn))
        mux.HandleFunc("/api/bridge/swarm/search", requireAuthOrControl(swarmEng.HandleSearch))
        mux.HandleFunc("/api/bridge/swarm/playbook/delete", requireAuth(swarmEng.HandleDeletePlaybook))
        mux.HandleFunc("/api/bridge/swarm/notes/clear", requireAuth(swarmEng.HandleClearNotes))
        mux.HandleFunc("/api/bridge/swarm/config", requireAuth(swarmEng.HandleConfig))

        // v5.3.0: OpencodeX GitHub Workspace Automation (encrypted PAT, repo dropdown + strict single-repo lock,
        // 1-tap Local/GitHub mode toggle with local build lock, live API rate limit, 15-20s push cooldown, NO repo purging)
        mux.HandleFunc("/api/bridge/github/status", requireAuthOrControl(cloudMgr.HandleStatus))
        mux.HandleFunc("/api/bridge/github/connect", requireAuth(cloudMgr.HandleConnect))
        mux.HandleFunc("/api/bridge/github/repos", requireAuth(cloudMgr.HandleRepos))
        mux.HandleFunc("/api/bridge/github/lock", requireAuth(cloudMgr.HandleLock))
        mux.HandleFunc("/api/bridge/github/unlock", requireAuth(cloudMgr.HandleUnlock))
        mux.HandleFunc("/api/bridge/github/mode", requireAuth(cloudMgr.HandleMode))
        mux.HandleFunc("/api/bridge/github/cooldown", requireAuth(cloudMgr.HandleCooldown))
        mux.HandleFunc("/api/bridge/github/rate-limit", requireAuth(cloudMgr.HandleRateLimit))
        mux.HandleFunc("/api/bridge/github/push", requireAuthOrControl(cloudMgr.HandlePush))
        mux.HandleFunc("/api/bridge/github/dispatch", requireAuthOrControl(cloudMgr.HandleDispatch))
        mux.HandleFunc("/api/bridge/github/runs", requireAuthOrControl(cloudMgr.HandleRuns))
        mux.HandleFunc("/api/bridge/github/pull", requireAuthOrControl(cloudMgr.HandlePull))
        mux.HandleFunc("/api/bridge/github/disconnect", requireAuth(cloudMgr.HandleDisconnect))
        // Non-destructive legacy aliases for existing scripts (clean/purge permanently removed)
        mux.HandleFunc("/api/bridge/cloud/status", requireAuthOrControl(cloudMgr.HandleStatus))
        mux.HandleFunc("/api/bridge/cloud/push", requireAuthOrControl(cloudMgr.HandlePush))
        mux.HandleFunc("/api/bridge/cloud/dispatch", requireAuthOrControl(cloudMgr.HandleDispatch))
        mux.HandleFunc("/api/bridge/cloud/runs", requireAuthOrControl(cloudMgr.HandleRuns))
        mux.HandleFunc("/api/bridge/cloud/pull", requireAuthOrControl(cloudMgr.HandlePull))

        // Git tool endpoints
        mux.HandleFunc("/api/bridge/git/status", requireAuth(wsSvc.HandleGitStatus))
        mux.HandleFunc("/api/bridge/git/clone", requireAuth(wsSvc.HandleGitClone))
        mux.HandleFunc("/api/bridge/git/log", requireAuth(wsSvc.HandleGitLog))
        mux.HandleFunc("/api/bridge/git/diff", requireAuth(wsSvc.HandleGitDiff))
        mux.HandleFunc("/api/bridge/git/commit", requireAuth(wsSvc.HandleGitCommit))
        // v4.6.0: interactive git — selective staging, discard, branches, pull/push.
        mux.HandleFunc("/api/bridge/git/stage", requireAuth(wsSvc.HandleGitStage))
        mux.HandleFunc("/api/bridge/git/discard", requireAuth(wsSvc.HandleGitDiscard))
        mux.HandleFunc("/api/bridge/git/branches", requireAuth(wsSvc.HandleGitBranches))
        mux.HandleFunc("/api/bridge/git/branch", requireAuth(wsSvc.HandleGitBranchOp))
        mux.HandleFunc("/api/bridge/git/pull", requireAuth(wsSvc.HandleGitPull))
        mux.HandleFunc("/api/bridge/git/push", requireAuth(wsSvc.HandleGitPush))

        // BYOAK agent harness (Claude-Code-style agentic tool loop on-device):
        // runs the tool loop with the user's own API keys and streams typed SSE
        // events; /models lists the provider's catalog with key rotation.
        mux.HandleFunc("/api/bridge/harness/run", requireAuth(harnessSvc.HandleRun))
        mux.HandleFunc("/api/bridge/harness/models", requireAuth(harnessSvc.HandleModels))

        // Engine logs (ring buffer from the managed opencode serve process)
        mux.HandleFunc("/api/bridge/opencode/logs", requireAuth(func(w http.ResponseWriter, r *http.Request) {
                tail := 200
                if v, err := strconv.Atoi(r.URL.Query().Get("tail")); err == nil && v > 0 && v <= 400 {
                        tail = v
                }
                st := mgr.Status(true)
                logs := st.Logs
                if len(logs) > tail {
                        logs = logs[len(logs)-tail:]
                }
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "logs":    logs,
                        "running": st.Running,
                })
        }))

        // AntiGem Path B relay: `/api/opencode/x/...` -> OpenCode `/api/...` (SSE-safe)
        mux.HandleFunc("/api/opencode/x/", requireAuth(mgr.ServeProxy))
        // Also relay direct `/api/...` calls seamlessly to OpenCode
        mux.HandleFunc("/api/", requireAuth(mgr.ServeProxy))

        addr := fmt.Sprintf("127.0.0.1:%d", *port)
        ln, err := net.Listen("tcp", addr)
        if err != nil {
                fmt.Fprintf(os.Stderr, "opencodex-bridge: failed to bind %s: %v\n", addr, err)
                return 1
        }

        srv := &http.Server{
                Handler:           mux,
                ReadHeaderTimeout: 15 * time.Second,
        }

        if *autoStart {
                go func() {
                        if _, err := mgr.ResolveBinary(); err == nil {
                                if err := mgr.Start(context.Background()); err != nil {
                                        fmt.Fprintf(os.Stderr, "opencodex-bridge: autostart opencode failed: %v\n", err)
                                }
                        }
                }()
        }

        sigCh := make(chan os.Signal, 1)
        signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
        go func() {
                <-sigCh
                fmt.Println("opencodex-bridge: shutting down")
                cloudMgr.Stop()
                swarmEng.Stop()
                controlHub.StopAll()
                mgr.Stop()
                ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
                defer cancel()
                _ = srv.Shutdown(ctx)
        }()

        fmt.Printf("opencodex-bridge %s listening on http://%s (prefix=%s)\n", bridgeVersion, addr, *prefix)
        if err := srv.Serve(ln); err != nil && err != http.ErrServerClosed {
                fmt.Fprintf(os.Stderr, "opencodex-bridge: serve error: %v\n", err)
                return 1
        }
        return 0
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
        w.Header().Set("Content-Type", "application/json")
        w.WriteHeader(code)
        _ = json.NewEncoder(w).Encode(v)
}

// bearerTokenMatches validates an "Authorization: Bearer <token>" header
// against the configured token (constant-time compare). The `?token=` query
// parameter is intentionally NOT accepted anymore (v4.5.4 P2-6): tokens in
// URLs leak via logs, shell history and referrers.
func bearerTokenMatches(header, authToken string) bool {
        if !strings.HasPrefix(header, "Bearer ") {
                return false
        }
        got := strings.TrimSpace(strings.TrimPrefix(header, "Bearer "))
        return subtle.ConstantTimeCompare([]byte(got), []byte(authToken)) == 1
}
