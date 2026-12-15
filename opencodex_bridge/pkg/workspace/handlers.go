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
	"strconv"
	"strings"
	"syscall"
	"time"
)

type Service struct {
	PrefixDir      string
	HomeDir        string
	WorkspaceDir   string
	CommandGuard   func(cmd string) string
	GitRemoteGuard func(remoteURL string) string
}

// CheckCommandGuard returns a non-empty refusal reason when GitHub Workspace
// mode blocks a local build/scaffolding command or cross-repo access.
func (s *Service) CheckCommandGuard(cmd string) string {
	if s == nil || s.CommandGuard == nil {
		return ""
	}
	return s.CommandGuard(cmd)
}

// CheckGitRemoteGuard returns a non-empty refusal reason when GitHub Workspace
// mode locks git operations to a single repository and remoteURL targets another.
func (s *Service) CheckGitRemoteGuard(remoteURL string) string {
	if s == nil || s.GitRemoteGuard == nil {
		return ""
	}
	return s.GitRemoteGuard(remoteURL)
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

// execMaxTimeoutMs is the hard ceiling for the exec endpoint's timeoutMs.
// Values above it are rejected with 400 (v4.5.4 P2-4) instead of being
// silently clamped to the 30 s default.
const execMaxTimeoutMs = 120_000

// Package-install preflight floors (incident report 3.2). A package job that
// starts below either floor risks the Android low-memory killer taking down
// the whole app (bridge + OpenCode + UI share one UID).
const (
	preflightMinMemAvailableBytes = 800 << 20 // 800 MB
	preflightMinDiskFreeBytes     = 500 << 20 // 500 MB
)

// memAvailableBytes reads MemAvailable from /proc/meminfo. The injector keeps
// the handler testable on dev hosts; zero fallback means "unknown".
var memAvailableBytes = func() int64 {
	data, err := os.ReadFile("/proc/meminfo")
	if err != nil {
		return 0
	}
	for _, line := range strings.Split(string(data), "\n") {
		if strings.HasPrefix(line, "MemAvailable:") {
			fields := strings.Fields(line)
			if len(fields) >= 2 {
				if kb, err := strconv.ParseInt(fields[1], 10, 64); err == nil {
					return kb * 1024
				}
			}
		}
	}
	return 0
}

// diskFreeBytes reports free bytes of the filesystem holding dir (0 = unknown).
var diskFreeBytes = func(dir string) int64 {
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		return 0
	}
	return int64(st.Bavail) * int64(st.Bsize)
}

// packageInstallPreflight returns a non-empty refusal reason when command
// looks like a package-manager install/upgrade and the device is below the
// safe RAM/disk floors. Normal commands are never blocked. dir is the
// directory the job would run in (its filesystem is checked for free space).
func packageInstallPreflight(cmdStr, dir string) string {
	if !looksLikePackageInstall(cmdStr) {
		return ""
	}
	if mem := memAvailableBytes(); mem > 0 && mem < preflightMinMemAvailableBytes {
		return fmt.Sprintf(
			"refusing package install: only %d MB RAM available (needs >= %d MB free). Close other apps, free memory, then retry; a heavy install under memory pressure can get OpencodeX killed by Android",
			mem/(1<<20), preflightMinMemAvailableBytes/(1<<20))
	}
	checkDir := dir
	if checkDir == "" {
		checkDir = "/"
	}
	if free := diskFreeBytes(checkDir); free > 0 && free < preflightMinDiskFreeBytes {
		return fmt.Sprintf(
			"refusing package install: only %d MB disk free (needs >= %d MB). Run `pkg clean` or delete files, then retry",
			free/(1<<20), preflightMinDiskFreeBytes/(1<<20))
	}
	return ""
}

// looksLikePackageInstall detects package-manager install/upgrade/downgrade
// invocations (apt, apt-get, pkg, dpkg, npm, pip, pip3, cargo, gem). It scans
// the raw command text for the binary at a word boundary followed by the
// install-family subcommand, so `apt-get install -y figlet` matches while
// `echo apt-get install` (inside a string) still matches conservatively —
// false positives only cost one cheap resource check.
func looksLikePackageInstall(cmdStr string) bool {
	managers := []string{"apt-get", "apt", "pkg", "dpkg", "npm", "pnpm", "yarn", "pip", "pip3", "cargo", "gem"}
	fields := strings.Fields(cmdStr)
	for i, f := range fields {
		base := f
		if idx := strings.LastIndex(f, "/"); idx >= 0 {
			base = f[idx+1:]
		}
		isManager := false
		for _, m := range managers {
			if base == m {
				isManager = true
				break
			}
		}
		if !isManager {
			continue
		}
		// Look ahead a few tokens for an install-family word; package
		// commands put the subcommand early (`apt install`, `npm i pkg`,
		// `cargo add`, `pip install -q requests`).
		for j := i + 1; j < len(fields) && j <= i+4; j++ {
			w := strings.ToLower(fields[j])
			if w == "install" || w == "add" || w == "-i" || w == "--install" || w == "upgrade" || w == "i" {
				return true
			}
		}
	}
	return false
}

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
	if req.TimeoutMs > 0 {
		// v4.5.4 (P2-4): over-limit timeouts used to be SILENTLY ignored
		// and fall back to the 30 s default — a caller asking for 5 min
		// got 30 s without any hint, which is exactly how long package
		// installs got killed mid-download. Reject over-limit values
		// with a clear 400 so callers can react.
		if req.TimeoutMs > execMaxTimeoutMs {
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": fmt.Sprintf(
					"timeoutMs %d exceeds the %d ms cap for this endpoint; split the work or use the package-job flow",
					req.TimeoutMs, execMaxTimeoutMs),
			})
			return
		}
		timeout = time.Duration(req.TimeoutMs) * time.Millisecond
	}

	// v4.5.4 (incident 3.2): a heavy package install under memory pressure
	// got the whole app LMK-killed (310 MB apt download + UI + OpenCode +
	// swap on a 5.4 GB device). Refuse package-manager installs when free
	// RAM or disk is below a safe floor instead of gambling the runtime.
	if reason := s.CheckCommandGuard(cmdStr); reason != "" {
		writeJSON(w, http.StatusForbidden, map[string]string{"error": reason})
		return
	}
	if reason := packageInstallPreflight(cmdStr, dir); reason != "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": reason})
		return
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
