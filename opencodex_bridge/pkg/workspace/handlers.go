package workspace

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io/fs"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"syscall"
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

// execMaxOutputBytes caps how much stdout/stderr the exec endpoint buffers in
// RAM before truncating (P1-3 hardening: a `yes`-style generator used to buffer
// its entire output in memory before the response was written).
const execMaxOutputBytes = 1 << 20 // 1 MiB

// resolveDirErr maps the requested directory onto a concrete, absolute path.
// An empty request resolves to the active workspace; an explicit request that
// does not exist (or is not a directory) is an ERROR — the old silent fallback
// ran commands in the wrong place (P1-4).
func (s *Service) resolveDirErr(requested string) (string, error) {
	dir := strings.TrimSpace(requested)
	if dir == "" {
		dir = s.WorkspaceDir
	}
	clean := filepath.Clean(dir)
	if !filepath.IsAbs(clean) {
		// cmd.Dir only resolves relative paths while the bridge process
		// happens to have cwd=$WORKSPACE; absolutize explicitly.
		if abs, err := filepath.Abs(clean); err == nil {
			clean = abs
		}
	}
	if fi, err := os.Stat(clean); err == nil && fi.IsDir() {
		return clean, nil
	}
	return "", fmt.Errorf("directory not found: %s", requested)
}

func (s *Service) HandleListFiles(w http.ResponseWriter, r *http.Request) {
	dir, dirErr := s.resolveDirErr(r.URL.Query().Get("dir"))
	if dirErr != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": dirErr.Error()})
		return
	}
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
	dir, dirErr := s.resolveDirErr(req.Dir)
	if dirErr != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": dirErr.Error()})
		return
	}
	timeout := 30 * time.Second
	if req.TimeoutMs > 0 && req.TimeoutMs <= 120_000 {
		timeout = time.Duration(req.TimeoutMs) * time.Millisecond
	}

	// Shared shell resolution (bash -> prefix sh -> system shells) with the
	// dev-host /bin/sh fallback, identical to the harness bash tool.
	shell := s.ShellPath()

	ctx, cancel := context.WithTimeout(r.Context(), timeout)
	defer cancel()
	start := time.Now()
	cmd := exec.CommandContext(ctx, shell, "-c", cmdStr)
	cmd.Dir = dir
	cmd.Env = s.shellEnv(dir)
	HardenCommand(cmd)

	buf := NewBoundedBuffer(execMaxOutputBytes)
	cmd.Stdout = buf
	cmd.Stderr = buf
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
		Output:     strings.TrimRight(buf.String()+buf.TruncationNote(), "\r\n"),
		ExitCode:   exitCode,
		DurationMs: time.Since(start).Milliseconds(),
		Dir:        dir,
	})
}

func (s *Service) HandleGitStatus(w http.ResponseWriter, r *http.Request) {
	// Jail-resolve like git/log|diff|commit so a symlinked or missing dir
	// cannot silently report the workspace root (P1-4 consistency fix).
	dir, dirErr := s.jailResolve(r.URL.Query().Get("dir"))
	if dirErr != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": dirErr.Error()})
		return
	}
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
	cmd := exec.CommandContext(ctx, gitBin, gitGlobalArgs()...)
	cmd.Args = append(cmd.Args, "status", "--short", "-b")
	cmd.Dir = dir
	cmd.Env = s.shellEnv(dir)
	HardenCommand(cmd)
	out, err := cmd.CombinedOutput()
	resp := map[string]interface{}{
		"available": true,
		"ok":        err == nil,
		"dir":       dir,
		"output":    strings.TrimSpace(string(out)),
	}
	if err != nil {
		// Distinguish "not a git repo" (normal text output) from real errors.
		if ee, ok := err.(*exec.ExitError); ok {
			resp["exitCode"] = ee.ExitCode()
		}
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Service) shellEnv(dir string) []string {
	tmpDir := filepath.Join(s.PrefixDir, "tmp")
	_ = os.MkdirAll(tmpDir, 0o755)
	certPath := filepath.Join(s.PrefixDir, "etc", "tls", "cert.pem")
	// On Android this is exactly the relocated-Termux PATH. On dev hosts
	// (go test) /system/bin does not exist; appending the classic FHS dirs
	// ONLY when they actually exist keeps shell/git working in tests while
	// leaving the device PATH byte-identical (/bin and /usr/bin are absent
	// in the app sandbox).
	path := filepath.Join(s.PrefixDir, "bin") + ":/system/bin:/system/xbin"
	for _, d := range []string{"/bin", "/usr/bin"} {
		if fi, err := os.Stat(d); err == nil && fi.IsDir() {
			path += ":" + d
		}
	}
	env := []string{
		"PREFIX=" + s.PrefixDir,
		"HOME=" + s.HomeDir,
		"PWD=" + dir,
		"TMPDIR=" + tmpDir,
		"PATH=" + path,
		"LD_LIBRARY_PATH=" + filepath.Join(s.PrefixDir, "lib"),
		"TERM=xterm-256color",
		"LANG=C.UTF-8",
		"SSL_CERT_FILE=" + certPath,
		"CURL_CA_BUNDLE=" + certPath,
		"GIT_SSL_CAINFO=" + certPath,
	}
	return env
}

// HardenCommand makes a command killable on timeout even when orphaned
// grandchildren keep the stdout/stderr pipes open (P1-2): the command runs in
// its own process group, the context cancel kills the WHOLE group, and
// WaitDelay bounds how long Wait waits on inherited pipes after the kill.
// Without this, `sleep 5` with a 500 ms timeout actually blocked ~5 s.
func HardenCommand(cmd *exec.Cmd) {
	if cmd.SysProcAttr == nil {
		cmd.SysProcAttr = &syscall.SysProcAttr{}
	}
	cmd.SysProcAttr.Setpgid = true
	cmd.Cancel = func() error {
		if cmd.Process != nil {
			return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL)
		}
		return nil
	}
	cmd.WaitDelay = 2 * time.Second
}

// BoundedBuffer is an io.Writer that keeps at most max bytes in RAM and counts
// the rest instead of accumulating it (P1-3 OOM hardening).
type BoundedBuffer struct {
	max     int
	buf     bytes.Buffer
	dropped int64
}

func NewBoundedBuffer(max int) *BoundedBuffer {
	return &BoundedBuffer{max: max}
}

func (b *BoundedBuffer) Write(p []byte) (int, error) {
	room := b.max - b.buf.Len()
	if room > 0 {
		if len(p) <= room {
			b.buf.Write(p)
			return len(p), nil
		}
		b.buf.Write(p[:room])
		b.dropped += int64(len(p) - room)
		return len(p), nil
	}
	b.dropped += int64(len(p))
	return len(p), nil
}

func (b *BoundedBuffer) String() string { return b.buf.String() }

// WriteString appends s subject to the same cap as Write.
func (b *BoundedBuffer) WriteString(s string) (int, error) {
	return b.Write([]byte(s))
}

// TruncationNote returns a human-readable marker when output was dropped,
// or "" when everything fit.
func (b *BoundedBuffer) TruncationNote() string {
	if b.dropped == 0 {
		return ""
	}
	return fmt.Sprintf("\n…[output truncated — %s more bytes were dropped]", humanBytes(b.dropped))
}

func humanBytes(n int64) string {
	switch {
	case n >= 1<<20:
		return fmt.Sprintf("%.1f MB", float64(n)/(1<<20))
	case n >= 1<<10:
		return fmt.Sprintf("%.1f KB", float64(n)/(1<<10))
	default:
		return fmt.Sprintf("%d", n)
	}
}

// IsSymlinkEntry reports whether a directory-walk entry is a symlink. WalkDir
// reports Lstat types, so symlinked files/dirs carry ModeSymlink. Search/grep
// walkers MUST NOT os.ReadFile such entries: ReadFile follows the link and
// would leak file contents from outside the jail (P1-1).
func IsSymlinkEntry(d fs.DirEntry) bool {
	return d != nil && d.Type()&fs.ModeSymlink != 0
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
