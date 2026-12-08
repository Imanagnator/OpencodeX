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
	gitMaxLogEntries  = 200
)

var safeCloneName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,80}$`)

type CloneRequest struct {
	URL       string `json:"url"`
	Name      string `json:"name,omitempty"`
	TimeoutMs int    `json:"timeoutMs,omitempty"`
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

func (s *Service) gitAvailable() bool {
	fi, err := os.Stat(s.gitBinary())
	return err == nil && fi.Mode()&0o111 != 0
}

// runGit executes git with the relocated prefix environment inside dir.
func (s *Service) runGit(ctx context.Context, dir string, timeout time.Duration, args ...string) (string, int, error) {
	if !s.gitAvailable() {
		return "", -1, fmt.Errorf("git is not installed in the relocated prefix yet")
	}
	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	cmd := exec.CommandContext(runCtx, s.gitBinary(), args...)
	cmd.Dir = dir
	cmd.Env = s.shellEnv(dir)
	outBytes, err := cmd.CombinedOutput()
	exitCode := 0
	if err != nil {
		if ee, ok := err.(*exec.ExitError); ok {
			exitCode = ee.ExitCode()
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
	name := strings.TrimSpace(req.Name)
	if name == "" {
		name = deriveRepoName(remote)
	}
	if !safeCloneName.MatchString(name) {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid folder name for clone"})
		return
	}
	wsRoot := s.WorkspaceDir
	target := filepath.Join(wsRoot, name)
	if _, err := os.Lstat(target); err == nil {
		writeJSON(w, http.StatusConflict, map[string]string{"error": "folder \"" + name + "\" already exists in the workspace"})
		return
	}
	timeout := gitCloneTimeout
	if req.TimeoutMs > 0 && req.TimeoutMs <= 900_000 {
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
	args := []string{"--no-pager", "diff", "HEAD", "--no-color"}
	if p := strings.TrimSpace(r.URL.Query().Get("path")); p != "" {
		args = append(args, "--", p)
	}
	out, exitCode, runErr := s.runGit(r.Context(), path, gitDefaultTimeout, args...)
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"ok":       exitCode == 0 || strings.Contains(out, "does not have any commits yet"),
		"dir":      path,
		"diff":     strings.TrimRight(out, "\n"),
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
	addOut, addCode, addErr := s.runGit(r.Context(), path, gitDefaultTimeout, "add", "-A")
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

func errString(err error) string {
	if err == nil {
		return ""
	}
	return err.Error()
}
