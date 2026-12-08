package workspace

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

type Service struct {
	PrefixDir    string
	HomeDir      string
	WorkspaceDir string
}

type FileEntry struct {
	Name       string `json:"name"`
	Path       string `json:"path"`
	IsDir      bool   `json:"isDir"`
	SizeBytes  int64  `json:"sizeBytes"`
	ModifiedMs int64  `json:"modifiedMs"`
}

type ExecRequest struct {
	Command   string `json:"command"`
	Dir       string `json:"dir,omitempty"`
	TimeoutMs int    `json:"timeoutMs,omitempty"`
}

type ExecResponse struct {
	Output     string `json:"output"`
	ExitCode   int    `json:"exitCode"`
	DurationMs int64  `json:"durationMs"`
	Dir        string `json:"dir"`
}

func (s *Service) resolveDir(requested string) string {
	dir := strings.TrimSpace(requested)
	if dir == "" {
		dir = s.WorkspaceDir
	}
	clean := filepath.Clean(dir)
	if fi, err := os.Stat(clean); err == nil && fi.IsDir() {
		return clean
	}
	return s.WorkspaceDir
}

func (s *Service) HandleListFiles(w http.ResponseWriter, r *http.Request) {
	dir := s.resolveDir(r.URL.Query().Get("dir"))
	entries, err := os.ReadDir(dir)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}
	out := make([]FileEntry, 0, len(entries))
	for _, e := range entries {
		info, err := e.Info()
		if err != nil {
			continue
		}
		out = append(out, FileEntry{
			Name:       e.Name(),
			Path:       filepath.Join(dir, e.Name()),
			IsDir:      e.IsDir(),
			SizeBytes:  info.Size(),
			ModifiedMs: info.ModTime().UnixMilli(),
		})
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].IsDir != out[j].IsDir {
			return out[i].IsDir
		}
		return strings.ToLower(out[i].Name) < strings.ToLower(out[j].Name)
	})
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"dir":     dir,
		"entries": out,
	})
}

func (s *Service) HandleExec(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "method not allowed"})
		return
	}
	var req ExecRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	cmdStr := strings.TrimSpace(req.Command)
	if cmdStr == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "empty command"})
		return
	}
	dir := s.resolveDir(req.Dir)
	timeout := 30 * time.Second
	if req.TimeoutMs > 0 && req.TimeoutMs <= 120_000 {
		timeout = time.Duration(req.TimeoutMs) * time.Millisecond
	}

	shell := filepath.Join(s.PrefixDir, "bin", "bash")
	if _, err := os.Stat(shell); err != nil {
		shell = filepath.Join(s.PrefixDir, "bin", "sh")
		if _, err2 := os.Stat(shell); err2 != nil {
			shell = "/system/bin/sh"
		}
	}

	ctx, cancel := context.WithTimeout(r.Context(), timeout)
	defer cancel()
	start := time.Now()
	cmd := exec.CommandContext(ctx, shell, "-c", cmdStr)
	cmd.Dir = dir
	cmd.Env = s.shellEnv(dir)

	var buf bytes.Buffer
	cmd.Stdout = &buf
	cmd.Stderr = &buf
	runErr := cmd.Run()
	exitCode := 0
	if runErr != nil {
		if ee, ok := runErr.(*exec.ExitError); ok {
			exitCode = ee.ExitCode()
		} else {
			exitCode = -1
		}
	}
	writeJSON(w, http.StatusOK, ExecResponse{
		Output:     strings.TrimRight(buf.String(), "\r\n"),
		ExitCode:   exitCode,
		DurationMs: time.Since(start).Milliseconds(),
		Dir:        dir,
	})
}

func (s *Service) HandleGitStatus(w http.ResponseWriter, r *http.Request) {
	dir := s.resolveDir(r.URL.Query().Get("dir"))
	gitBin := filepath.Join(s.PrefixDir, "bin", "git")
	if _, err := os.Stat(gitBin); err != nil {
		writeJSON(w, http.StatusOK, map[string]interface{}{
			"available": false,
			"dir":       dir,
			"status":    "git not installed yet (install via pkg install git)",
		})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, gitBin, "status", "--short", "-b")
	cmd.Dir = dir
	cmd.Env = s.shellEnv(dir)
	out, err := cmd.CombinedOutput()
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"available": true,
		"ok":        err == nil,
		"dir":       dir,
		"output":    strings.TrimSpace(string(out)),
	})
}

func (s *Service) shellEnv(dir string) []string {
	tmpDir := filepath.Join(s.PrefixDir, "tmp")
	_ = os.MkdirAll(tmpDir, 0o755)
	certPath := filepath.Join(s.PrefixDir, "etc", "tls", "cert.pem")
	env := []string{
		"PREFIX=" + s.PrefixDir,
		"HOME=" + s.HomeDir,
		"PWD=" + dir,
		"TMPDIR=" + tmpDir,
		"PATH=" + filepath.Join(s.PrefixDir, "bin") + ":/system/bin:/system/xbin",
		"LD_LIBRARY_PATH=" + filepath.Join(s.PrefixDir, "lib"),
		"TERM=xterm-256color",
		"LANG=C.UTF-8",
		"SSL_CERT_FILE=" + certPath,
		"CURL_CA_BUNDLE=" + certPath,
		"GIT_SSL_CAINFO=" + certPath,
	}
	return env
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
