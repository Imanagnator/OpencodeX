package workspace

import (
        "context"
        "encoding/json"
        "fmt"
        "net/http"
        "os"
        "os/exec"
        "path/filepath"
        "regexp"
        "strconv"
        "strings"
        "time"
)

const (
        gitDefaultTimeout = 30 * time.Second
        gitCloneTimeout   = 600 * time.Second
        // gitCloneMaxTimeoutMs rejects over-limit clone timeouts with 400
        // (v4.5.4 P2-4) instead of silently reverting to gitCloneTimeout.
        gitCloneMaxTimeoutMs = 900_000
        gitMaxLogEntries     = 200
        // maxUntrackedDiffFiles caps how many untracked files get a synthetic
        // new-file diff in the git panel (keeps responses bounded).
        maxUntrackedDiffFiles = 20
)

var safeCloneName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,80}$`)

type CloneRequest struct {
        URL       string `json:"url"`
        Name      string `json:"name,omitempty"`
        TimeoutMs int    `json:"timeoutMs,omitempty"`
        // Dir optionally selects the parent folder to clone into (jail-resolved).
        // Blank keeps the legacy behavior: clone into the workspace root.
        Dir string `json:"dir,omitempty"`
}

type CommitRequest struct {
        Message string `json:"message"`
        Dir     string `json:"dir,omitempty"`
}

type GitCommitEntry struct {
        Hash      string `json:"hash"`
        Author    string `json:"author"`
        Timestamp int64  `json:"timestamp"`
        Subject   string `json:"subject"`
}

func (s *Service) gitBinary() string {
        return filepath.Join(s.PrefixDir, "bin", "git")
}

// gitGlobalArgs applies repo-independent git settings for every bridge-driven
// invocation: without core.quotepath=false, unicode paths come back C-quoted
// ("na\303\257ve file.txt") and the UI cannot round-trip them (P2-1).
func gitGlobalArgs() []string {
        return []string{"-c", "core.quotepath=false", "-c", "color.ui=false"}
}

func (s *Service) gitAvailable() bool {
        fi, err := os.Stat(s.gitBinary())
        return err == nil && fi.Mode()&0o111 != 0
}

// runGit executes git with the relocated prefix environment inside dir.
func (s *Service) runGit(ctx context.Context, dir string, timeout time.Duration, args ...string) (string, int, error) {
        return s.runGitEnv(ctx, dir, timeout, nil, args...)
}

// runGitEnv is runGit with extra environment variables appended (e.g.
// GIT_TERMINAL_PROMPT=0 for network operations that must never hang on a
// credential prompt Android cannot answer).
func (s *Service) runGitEnv(ctx context.Context, dir string, timeout time.Duration, extraEnv []string, args ...string) (string, int, error) {
        if !s.gitAvailable() {
                return "", -1, fmt.Errorf("git is not installed in the relocated prefix yet")
        }
        runCtx, cancel := context.WithTimeout(ctx, timeout)
        defer cancel()
        full := append([]string{}, gitGlobalArgs()...)
        full = append(full, args...)
        cmd := exec.CommandContext(runCtx, s.gitBinary(), full...)
        cmd.Dir = dir
        cmd.Env = append(s.shellEnv(dir), extraEnv...)
        HardenCommand(cmd)
        outBytes, err := cmd.CombinedOutput()
        exitCode := 0
        if err != nil {
                if ee, ok := err.(*exec.ExitError); ok {
                        exitCode = ee.ExitCode()
                        // A SIGKILLed git (timeout/cancel) is NOT a normal non-zero
                        // exit: without this check a 1 ms clone timeout returned
                        // exitCode=-1 with no error field (P2-11).
                        if runCtx.Err() == context.DeadlineExceeded {
                                return string(outBytes), exitCode, fmt.Errorf("git timed out after %s", timeout)
                        }
                        if runCtx.Err() == context.Canceled {
                                return string(outBytes), exitCode, fmt.Errorf("git was canceled")
                        }
                } else {
                        exitCode = -1
                        if runCtx.Err() == context.DeadlineExceeded {
                                return string(outBytes), exitCode, fmt.Errorf("git timed out after %s", timeout)
                        }
                        return string(outBytes), exitCode, err
                }
        }
        return string(outBytes), exitCode, nil
}

// hasUnbornHead reports whether dir is a git repository without any commit
// yet (`git diff HEAD` is a fatal error there and must not be used).
func (s *Service) hasUnbornHead(ctx context.Context, dir string) bool {
        out, code, _ := s.runGit(ctx, dir, gitDefaultTimeout, "rev-parse", "--verify", "-q", "HEAD")
        _ = out
        return code != 0
}

// untrackedFiles lists intent-to-add candidates, newest capped. Returns at
// most maxUntrackedDiffFiles entries so the diff response stays bounded.
func (s *Service) untrackedFiles(ctx context.Context, dir string) []string {
        out, code, _ := s.runGit(ctx, dir, gitDefaultTimeout, "ls-files", "--others", "--exclude-standard")
        if code != 0 {
                return nil
        }
        files := []string{}
        for _, line := range strings.Split(out, "\n") {
                line = strings.TrimSpace(line)
                if line != "" {
                        files = append(files, line)
                }
        }
        if len(files) > maxUntrackedDiffFiles {
                files = files[:maxUntrackedDiffFiles]
        }
        return files
}

// diffUntrackedFile builds a synthetic new-file diff for one untracked path
// (read-only: unlike `git add -N` it does not touch the index).
func (s *Service) diffUntrackedFile(ctx context.Context, dir, rel string) string {
        out, _, _ := s.runGit(ctx, dir, gitDefaultTimeout,
                "diff", "--no-index", "--no-color", "--", "/dev/null", rel)
        return strings.TrimRight(out, "\n")
}

func (s *Service) HandleGitClone(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req CloneRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        remote := strings.TrimSpace(req.URL)
        if remote == "" || !(strings.HasPrefix(remote, "https://") || strings.HasPrefix(remote, "http://") || strings.HasPrefix(remote, "git@") || strings.HasPrefix(remote, "ssh://")) {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "repository URL must start with https:// (or git@/ssh://)"})
                return
        }
        if reason := s.CheckGitRemoteGuard(remote); reason != "" {
                writeJSON(w, http.StatusForbidden, map[string]string{"error": reason})
                return
        }
        name := strings.TrimSpace(req.Name)
        if name == "" {
                name = deriveRepoName(remote)
        }
        if !safeCloneName.MatchString(name) {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid folder name for clone"})
                return
        }
        // v5.2.0: an explicit Dir (the current chat's folder) overrides the
        // workspace root as the clone target. Refuse jail escapes with a 400.
        wsRoot := s.WorkspaceDir
        if d := strings.TrimSpace(req.Dir); d != "" {
                resolved, jerr := s.JailResolve(d)
                if jerr != nil {
                        writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid clone target directory"})
                        return
                }
                wsRoot = resolved
        }
        target := filepath.Join(wsRoot, name)
        if _, err := os.Lstat(target); err == nil {
                writeJSON(w, http.StatusConflict, map[string]string{"error": "folder \"" + name + "\" already exists in the workspace"})
                return
        }
        timeout := gitCloneTimeout
        if req.TimeoutMs > 0 {
                // v4.5.4 (P2-4): over-limit timeouts used to silently fall back to the
                // 600 s default. Reject them with a clear 400 like the exec endpoint.
                if req.TimeoutMs > gitCloneMaxTimeoutMs {
                        writeJSON(w, http.StatusBadRequest, map[string]string{
                                "error": fmt.Sprintf("timeoutMs %d exceeds the %d ms cap for clone", req.TimeoutMs, gitCloneMaxTimeoutMs),
                        })
                        return
                }
                timeout = time.Duration(req.TimeoutMs) * time.Millisecond
        }
        start := time.Now()
        out, exitCode, runErr := s.runGit(r.Context(), wsRoot, timeout, "clone", "--progress", remote, name)
        resp := map[string]interface{}{
                "ok":         exitCode == 0,
                "name":       name,
                "path":       target,
                "output":     strings.TrimSpace(out),
                "exitCode":   exitCode,
                "durationMs": time.Since(start).Milliseconds(),
        }
        if runErr != nil {
                resp["error"] = runErr.Error()
        }
        if exitCode != 0 {
                // Clean up failed partial clones so the folder is not left behind.
                _ = os.RemoveAll(target)
                writeJSON(w, http.StatusOK, resp)
                return
        }
        writeJSON(w, http.StatusOK, resp)
}

func deriveRepoName(remote string) string {
        trimmed := strings.TrimSuffix(strings.TrimRight(remote, "/"), ".git")
        if idx := strings.LastIndexAny(trimmed, "/:"); idx >= 0 {
                return trimmed[idx+1:]
        }
        return "repo-" + strconv.FormatInt(time.Now().Unix(), 10)
}

func (s *Service) HandleGitLog(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
                return
        }
        dir := r.URL.Query().Get("dir")
        path, err := s.jailResolve(dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        limit := atoiDefault(r.URL.Query().Get("limit"), 30)
        if limit <= 0 || limit > gitMaxLogEntries {
                limit = 30
        }
        out, exitCode, runErr := s.runGit(r.Context(), path, gitDefaultTimeout,
                "--no-pager", "log", "--pretty=format:%H%x1f%an%x1f%at%x1f%s", "-n", strconv.Itoa(limit))
        if runErr != nil && exitCode == -1 {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": runErr.Error()})
                return
        }
        commits := []GitCommitEntry{}
        lines := strings.Split(strings.TrimRight(out, "\n"), "\n")
        for _, line := range lines {
                parts := strings.Split(line, "\x1f")
                if len(parts) != 4 {
                        continue
                }
                ts, _ := strconv.ParseInt(parts[2], 10, 64)
                commits = append(commits, GitCommitEntry{
                        Hash:      parts[0],
                        Author:    parts[1],
                        Timestamp: ts,
                        Subject:   parts[3],
                })
        }
        ok := exitCode == 0
        if !ok && strings.Contains(out, "does not have any commits yet") {
                ok = true
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":        ok,
                "dir":       path,
                "commits":   commits,
                "exitCode":  exitCode,
                "rawOutput": strings.TrimSpace(out),
                "error":     errString(runErr),
        })
}

func (s *Service) HandleGitDiff(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
                return
        }
        dir := r.URL.Query().Get("dir")
        path, err := s.jailResolve(dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        pathFilter := strings.TrimSpace(r.URL.Query().Get("path"))

        // P2-1 diff strategy:
        //  - born HEAD  -> `git diff HEAD` (staged + unstaged)
        //  - unborn HEAD-> `git diff --cached` (a fresh repo has no HEAD; the old
        //                 code returned the raw fatal text as the diff)
        //  - BOTH       -> synthetic new-file diffs for untracked files, which
        //                 `git diff HEAD` never shows.
        var diffs []string
        unborn := s.hasUnbornHead(r.Context(), path)
        var exitCode int
        var runErr error
        if unborn {
                out, code, e := s.runGit(r.Context(), path, gitDefaultTimeout, "--no-pager", "diff", "--cached", "--no-color")
                exitCode, runErr = code, e
                if strings.TrimSpace(out) != "" {
                        diffs = append(diffs, strings.TrimRight(out, "\n"))
                }
        } else {
                args := []string{"--no-pager", "diff", "HEAD", "--no-color"}
                if pathFilter != "" {
                        args = append(args, "--", pathFilter)
                }
                out, code, e := s.runGit(r.Context(), path, gitDefaultTimeout, args...)
                exitCode, runErr = code, e
                if strings.TrimSpace(out) != "" {
                        diffs = append(diffs, strings.TrimRight(out, "\n"))
                }
        }

        // Untracked files (bounded): only when no path filter is set, so a
        // per-file query still answers exactly what was asked.
        if pathFilter == "" {
                for _, rel := range s.untrackedFiles(r.Context(), path) {
                        if d := s.diffUntrackedFile(r.Context(), path, rel); d != "" {
                                diffs = append(diffs, d)
                        }
                }
        }

        combined := strings.Join(diffs, "\n")
        ok := exitCode == 0 || strings.Contains(combined, "does not have any commits yet")
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":       ok,
                "dir":      path,
                "diff":     combined,
                "exitCode": exitCode,
                "error":    errString(runErr),
        })
}

func (s *Service) HandleGitCommit(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req CommitRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        message := strings.TrimSpace(req.Message)
        if message == "" {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "commit message is required"})
                return
        }
        path, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        // Scope `add -A` to the selected directory unless it IS the repository
        // root: committing from a subdirectory used to stage the ENTIRE repo
        // because plain `git add -A` is repo-wide regardless of cwd (P2-1).
        addArgs := []string{"add", "-A"}
        if toplevel, code, _ := s.runGit(r.Context(), path, gitDefaultTimeout, "rev-parse", "--show-toplevel"); code == 0 {
                if strings.TrimSpace(toplevel) != path {
                        addArgs = append(addArgs, "--", ".")
                }
        }
        addOut, addCode, addErr := s.runGit(r.Context(), path, gitDefaultTimeout, addArgs...)
        if addErr != nil || addCode != 0 {
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "ok": false, "stage": "add", "output": strings.TrimSpace(addOut), "error": errString(addErr),
                })
                return
        }
        commitOut, commitCode, commitErr := s.runGit(r.Context(), path, gitDefaultTimeout, "commit", "-m", message)
        ok := commitCode == 0
        if !ok && strings.Contains(commitOut, "nothing to commit") {
                ok = true
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":       ok,
                "stage":    "commit",
                "output":   strings.TrimSpace(commitOut),
                "exitCode": commitCode,
                "error":    errString(commitErr),
        })
}

// ── v4.6.0: interactive git — stage/unstage, discard, branches, pull, push ──

const (
        // gitNetworkTimeout is the default for pull/push; capped at 600 s like
        // clone because a slow mobile link legitimately needs minutes.
        gitNetworkTimeout      = 120 * time.Second
        gitNetworkMaxTimeoutMs = 600_000
)

// safeBranchName matches git-check-refnames' practical subset for a single
// branch name: no leading dash, no "..", no ".lock" suffix, no control
// characters, no component starting with "." or ending with ".".
var safeBranchName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._/-]{0,120}$`)

// validateGitPaths rejects absolute paths, ".." traversal and empty entries
// BEFORE anything reaches git. Paths stay repo-relative (the client sends
// what `git status --short` printed); the handler already runs inside the
// jail-resolved dir, and `--` separators prevent option injection.
func validateGitPaths(paths []string) error {
        if len(paths) == 0 {
                return fmt.Errorf("paths must not be empty")
        }
        if len(paths) > 200 {
                return fmt.Errorf("too many paths (max 200)")
        }
        for _, p := range paths {
                trimmed := strings.TrimSpace(p)
                if trimmed == "" {
                        return fmt.Errorf("empty path entry")
                }
                if strings.HasPrefix(trimmed, "/") || strings.Contains(trimmed, "..") || strings.Contains(trimmed, "\x00") {
                        return fmt.Errorf("invalid path %q", p)
                }
        }
        return nil
}

// isPathTracked reports whether rel is in the git index (staged or committed).
func (s *Service) isPathTracked(ctx context.Context, dir, rel string) bool {
        _, code, _ := s.runGit(ctx, dir, gitDefaultTimeout, "ls-files", "--error-unmatch", "--", rel)
        return code == 0
}

type StageRequest struct {
        Dir     string   `json:"dir"`
        Paths   []string `json:"paths"`
        Unstage bool     `json:"unstage,omitempty"`
}

// HandleGitStage stages (`git add -- <paths>`) or unstages (`git reset -q
// HEAD -- <paths>`, falling back to `git rm --cached -q --` in an unborn-HEAD
// repo where HEAD does not exist yet) explicit paths. Selective staging was
// missing entirely — the only path to the index was commit's blanket
// `add -A`.
func (s *Service) HandleGitStage(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req StageRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if err := validateGitPaths(req.Paths); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        var args []string
        if req.Unstage {
                if s.hasUnbornHead(r.Context(), path) {
                        // Nothing can be unstaged against a nonexistent HEAD; undo the
                        // index entry instead so the file returns to untracked.
                        args = []string{"rm", "--cached", "-q", "--"}
                } else {
                        args = []string{"reset", "-q", "HEAD", "--"}
                }
        } else {
                args = []string{"add", "--"}
        }
        args = append(args, req.Paths...)
        out, code, runErr := s.runGit(r.Context(), path, gitDefaultTimeout, args...)
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":       code == 0,
                "unstage":  req.Unstage,
                "output":   strings.TrimSpace(out),
                "exitCode": code,
                "error":    errString(runErr),
        })
}

type DiscardRequest struct {
        Dir   string   `json:"dir"`
        Paths []string `json:"paths"`
}

// HandleGitDiscard restores working-tree files to their LAST STAGED state
// (`git checkout -q -- <path>` — the same semantics as "discard changes" in
// every mainstream git UI) and DELETES untracked files that were explicitly
// selected. Files tracked in the index are never removed from disk; paths
// are jail-validated before any git or filesystem call.
func (s *Service) HandleGitDiscard(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req DiscardRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if err := validateGitPaths(req.Paths); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        var restored, removed []string
        var failures []string
        for _, rel := range req.Paths {
                clean := strings.TrimSpace(rel)
                if s.isPathTracked(r.Context(), path, clean) {
                        out, code, runErr := s.runGit(r.Context(), path, gitDefaultTimeout, "checkout", "-q", "--", clean)
                        if code != 0 {
                                failures = append(failures, fmt.Sprintf("%s: %s", clean, strings.TrimSpace(out)))
                        } else {
                                restored = append(restored, clean)
                        }
                        _ = runErr
                        continue
                }
                // Untracked: discard = delete the file (it exists nowhere in git).
                target := filepath.Join(path, filepath.FromSlash(clean))
                if !strings.HasPrefix(target, path+string(filepath.Separator)) && target != path {
                        failures = append(failures, fmt.Sprintf("%s: outside the selected directory", clean))
                        continue
                }
                fi, statErr := os.Lstat(target)
                if statErr != nil {
                        failures = append(failures, fmt.Sprintf("%s: %v", clean, statErr))
                        continue
                }
                if fi.IsDir() && fi.Mode()&os.ModeSymlink == 0 {
                        failures = append(failures, fmt.Sprintf("%s: refusing to delete a directory", clean))
                        continue
                }
                if rmErr := os.Remove(target); rmErr != nil {
                        failures = append(failures, fmt.Sprintf("%s: %v", clean, rmErr))
                } else {
                        removed = append(removed, clean)
                }
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":       len(failures) == 0,
                "restored": restored,
                "removed":  removed,
                "failures": failures,
        })
}

type GitBranchEntry struct {
        Name     string `json:"name"`
        Current  bool   `json:"current"`
        Upstream string `json:"upstream,omitempty"`
        Hash     string `json:"hash,omitempty"`
}

// HandleGitBranches lists local branches with current/upstream markers.
func (s *Service) HandleGitBranches(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
                return
        }
        path, err := s.jailResolve(r.URL.Query().Get("dir"))
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        out, code, runErr := s.runGit(r.Context(), path, gitDefaultTimeout,
                "for-each-ref", "--format=%(refname:short)%09%(objectname:short)%09%(upstream:short)%09%(HEAD)", "refs/heads")
        branches := []GitBranchEntry{}
        current := ""
        for _, line := range strings.Split(out, "\n") {
                parts := strings.Split(strings.TrimRight(line, "\r"), "\t")
                if len(parts) < 4 {
                        continue
                }
                entry := GitBranchEntry{
                        Name:     parts[0],
                        Hash:     parts[1],
                        Upstream: parts[2],
                        Current:  parts[3] == "*",
                }
                if entry.Current {
                        current = entry.Name
                }
                branches = append(branches, entry)
        }
        ok := code == 0
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":       ok,
                "dir":      path,
                "current":  current,
                "branches": branches,
                "exitCode": code,
                "rawOutput": strings.TrimSpace(out),
                "error":    errString(runErr),
        })
}

type BranchRequest struct {
        Dir    string `json:"dir"`
        Name   string `json:"name"`
        From   string `json:"from,omitempty"`
        Create bool   `json:"create"`
}

// HandleGitBranchOp switches to an existing branch (create=false) or creates
// and checks out a new one (create=true, optionally from a start point).
func (s *Service) HandleGitBranchOp(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req BranchRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        name := strings.TrimSpace(req.Name)
        if !safeBranchName.MatchString(name) || strings.Contains(name, "..") ||
                        strings.HasSuffix(name, ".lock") || strings.Contains(name, "//") {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid branch name"})
                return
        }
        from := strings.TrimSpace(req.From)
        if from != "" && (!safeBranchName.MatchString(from) || strings.Contains(from, "..")) {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid start point"})
                return
        }
        path, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        var args []string
        if req.Create {
                args = []string{"checkout", "-q", "-b", name}
                if from != "" {
                        args = append(args, from)
                }
        } else {
                args = []string{"checkout", "-q", name}
        }
        out, code, runErr := s.runGit(r.Context(), path, gitDefaultTimeout, args...)
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":       code == 0,
                "branch":   name,
                "created":  req.Create,
                "output":   strings.TrimSpace(out),
                "exitCode": code,
                "error":    errString(runErr),
        })
}

type SyncRequest struct {
        Dir       string `json:"dir"`
        TimeoutMs int    `json:"timeoutMs,omitempty"`
}

func syncTimeout(req SyncRequest) time.Duration {
        timeout := gitNetworkTimeout
        if req.TimeoutMs > 0 && req.TimeoutMs <= gitNetworkMaxTimeoutMs {
                timeout = time.Duration(req.TimeoutMs) * time.Millisecond
        }
        return timeout
}

// noPromptEnv keeps network git from waiting on a credential helper or
// terminal prompt the Android sandbox can never answer (fail fast instead).
var noPromptEnv = []string{"GIT_TERMINAL_PROMPT=0"}

// HandleGitPull fast-forwards the current branch (`git pull --ff-only`).
// A diverged branch fails with git's own message instead of creating a merge
// commit the user cannot review or resolve on a phone.
func (s *Service) HandleGitPull(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req SyncRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if originURL, oCode, _ := s.runGit(r.Context(), path, gitDefaultTimeout, "remote", "get-url", "origin"); oCode == 0 {
                if reason := s.CheckGitRemoteGuard(strings.TrimSpace(originURL)); reason != "" {
                        writeJSON(w, http.StatusForbidden, map[string]string{"error": reason})
                        return
                }
        }
        timeout := syncTimeout(req)
        start := time.Now()
        out, code, runErr := s.runGitEnv(r.Context(), path, timeout, noPromptEnv, "pull", "--ff-only")
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":         code == 0,
                "output":     strings.TrimSpace(out),
                "exitCode":   code,
                "durationMs": time.Since(start).Milliseconds(),
                "error":      errString(runErr),
        })
}

// HandleGitPush pushes the current branch. Without a configured upstream it
// falls back to `git push -u origin <branch>` (the standard first-push flow);
// detached HEAD is rejected up front. HTTPS remotes need embedded
// credentials or a credential helper; SSH remotes need a loaded key — git's
// error surfaces verbatim when auth is missing (we never fake success).
func (s *Service) HandleGitPush(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req SyncRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if originURL, oCode, _ := s.runGit(r.Context(), path, gitDefaultTimeout, "remote", "get-url", "origin"); oCode == 0 {
                if reason := s.CheckGitRemoteGuard(strings.TrimSpace(originURL)); reason != "" {
                        writeJSON(w, http.StatusForbidden, map[string]string{"error": reason})
                        return
                }
        }
        branchOut, branchCode, _ := s.runGit(r.Context(), path, gitDefaultTimeout, "rev-parse", "--abbrev-ref", "HEAD")
        branch := strings.TrimSpace(branchOut)
        if branchCode != 0 || branch == "" || branch == "HEAD" {
                writeJSON(w, http.StatusOK, map[string]interface{}{
                        "ok":     false,
                        "output": "",
                        "error":  "detached HEAD — checkout a branch before pushing",
                })
                return
        }
        timeout := syncTimeout(req)
        start := time.Now()
        out, code, runErr := s.runGitEnv(r.Context(), path, timeout, noPromptEnv, "push")
        if code != 0 && strings.Contains(strings.ToLower(out), "upstream") {
                // No upstream configured: first push of a new branch.
                out, code, runErr = s.runGitEnv(r.Context(), path, timeout, noPromptEnv, "push", "-u", "origin", branch)
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":         code == 0,
                "branch":     branch,
                "output":     strings.TrimSpace(out),
                "exitCode":   code,
                "durationMs": time.Since(start).Milliseconds(),
                "error":      errString(runErr),
        })
}

func errString(err error) string {
        if err == nil {
                return ""
        }
        return err.Error()
}
