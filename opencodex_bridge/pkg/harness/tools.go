package harness

import (
	"bytes"
	"context"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"opencodex-bridge/pkg/workspace"
)

// This file implements the harness's native tool set — the same tool
// architecture Claude Code ships (Bash, Read, Write, Edit, Glob, Grep,
// TodoWrite), adapted to the on-device jail. Tool inputs come from the model
// as JSON objects; outputs are plain text fed back as tool_result blocks.

const (
	maxToolOutputBytes = 8 << 10 // tool_result payloads sent back to the model
	maxReadBytes       = 256 << 10
	maxBashTimeout     = 120 * time.Second
	defaultBashTimeout = 60 * time.Second
	maxGrepMatches     = 80
	maxGlobMatches     = 200
	maxTodoItems       = 32
	// maxBashMemoryBytes bounds the bash tool's in-RAM capture; the model
	// sees at most maxToolOutputBytes of it (P1-3: output used to buffer
	// unboundedly before the final truncation).
	maxBashMemoryBytes = 256 << 10
)

// toolSpec is one native tool exposed to the model. InputSchema follows the
// Anthropic input-schema shape; the OpenAI dialect reuses it verbatim as the
// function "parameters" object (same JSON-Schema subset).
type toolSpec struct {
	Name        string
	Description string
	Schema      map[string]any
}

// toolDefinitions returns the native tool set. Every tool is executable
// purely on-device inside the workspace jail.
func toolDefinitions() []toolSpec {
	return []toolSpec{
		{
			Name: "bash",
			Description: "Run a shell command inside the OpencodeX workspace " +
				"(relocated Termux environment on Android: busybox coreutils, git, " +
				"and anything installed via pkg). Use for builds, git, process " +
				"inspection, and anything the file tools cannot do. Output is " +
				"truncated; prefer targeted commands.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"command":    map[string]any{"type": "string", "description": "The shell command to run"},
					"timeout_ms": map[string]any{"type": "integer", "description": "Optional timeout in ms (max 120000, default 60000)"},
				},
				"required": []string{"command"},
			},
		},
		{
			Name: "read",
			Description: "Read a text file from the workspace with line numbers " +
				"(cat -n format). Paths are relative to the workspace root. Use " +
				"offset/limit for large files.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path":   map[string]any{"type": "string", "description": "File path relative to the workspace"},
					"offset": map[string]any{"type": "integer", "description": "1-based first line to read"},
					"limit":  map[string]any{"type": "integer", "description": "Max lines to return (default 500, max 2000)"},
				},
				"required": []string{"path"},
			},
		},
		{
			Name:        "write",
			Description: "Create or overwrite a text file in the workspace. Parent directories are created automatically.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path":    map[string]any{"type": "string", "description": "File path relative to the workspace"},
					"content": map[string]any{"type": "string", "description": "Full file content to write"},
				},
				"required": []string{"path", "content"},
			},
		},
		{
			Name: "edit",
			Description: "Exact string replacement inside an existing file. " +
				"old_string must match exactly and be unique unless replace_all is true.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path":        map[string]any{"type": "string", "description": "File to edit"},
					"old_string":  map[string]any{"type": "string", "description": "Exact text to replace"},
					"new_string":  map[string]any{"type": "string", "description": "Replacement text"},
					"replace_all": map[string]any{"type": "boolean", "description": "Replace every occurrence (default false)"},
				},
				"required": []string{"path", "old_string", "new_string"},
			},
		},
		{
			Name:        "glob",
			Description: `Find files by wildcard pattern, e.g. "**/*.kt" or "src/**/*.java". Results are sorted newest-first.`,
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"pattern": map[string]any{"type": "string", "description": "Glob pattern (** crosses directories)"},
				},
				"required": []string{"pattern"},
			},
		},
		{
			Name: "grep",
			Description: "Regex search across workspace text files. Returns " +
				"path:line:content matches (bounded). Skip node_modules/.git/build dirs.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"pattern": map[string]any{"type": "string", "description": "Regular expression (RE2 syntax)"},
					"glob":    map[string]any{"type": "string", "description": "Optional filename filter, e.g. *.kt"},
				},
				"required": []string{"pattern"},
			},
		},
		{
			Name: "todo_write",
			Description: "Maintain the run's task checklist so the user can follow " +
				"multi-step work. Rewrite the full list each time status changes.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"todos": map[string]any{
						"type": "array",
						"items": map[string]any{
							"type": "object",
							"properties": map[string]any{
								"content": map[string]any{"type": "string"},
								"status":  map[string]any{"type": "string", "description": "pending | in_progress | completed"},
							},
							"required": []string{"content", "status"},
						},
					},
				},
				"required": []string{"todos"},
			},
		},
	}
}

// toolInput is the parsed model-supplied input object.
type toolInput map[string]any

func (in toolInput) str(key string) string {
	if v, ok := in[key].(string); ok {
		return v
	}
	return ""
}

func (in toolInput) intVal(key string) int {
	switch v := in[key].(type) {
	case float64:
		return int(v)
	case int:
		return v
	default:
		return 0
	}
}

func (in toolInput) boolVal(key string) bool {
	v, _ := in[key].(bool)
	return v
}

// runTool executes one tool call inside the jail and returns the text that
// goes back to the model as the tool_result content.
func (s *Service) runTool(ctx context.Context, wsRoot string, name string, rawInput jsonish, todos *todoList) string {
	input := normalizeInput(rawInput)
	switch name {
	case "bash":
		return s.toolBash(ctx, wsRoot, input)
	case "read":
		return s.toolRead(wsRoot, input)
	case "write":
		return s.toolWrite(wsRoot, input)
	case "edit":
		return s.toolEdit(wsRoot, input)
	case "glob":
		return s.toolGlob(wsRoot, input)
	case "grep":
		return s.toolGrep(wsRoot, input)
	case "todo_write":
		return toolTodoWrite(input, todos)
	default:
		return fmt.Sprintf("Error: unknown tool %q", name)
	}
}

// jsonish is the model-supplied tool input before normalization.
type jsonish = map[string]any

func normalizeInput(raw jsonish) toolInput {
	out := toolInput{}
	for k, v := range raw {
		out[k] = v
	}
	return out
}

// toolBash runs a command in the prefix shell, cwd = workspace root.
func (s *Service) toolBash(ctx context.Context, wsRoot string, in toolInput) string {
	command := strings.TrimSpace(in.str("command"))
	if command == "" {
		return "Error: bash tool requires a non-empty \"command\""
	}
	timeout := defaultBashTimeout
	if ms := in.intVal("timeout_ms"); ms > 0 {
		timeout = time.Duration(ms) * time.Millisecond
		if timeout > maxBashTimeout {
			timeout = maxBashTimeout
		}
	}
	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	cmd := exec.CommandContext(runCtx, s.Workspace.ShellPath(), "-c", command)
	cmd.Dir = wsRoot
	cmd.Env = s.Workspace.ShellEnv(wsRoot)
	// P1-2: run in a dedicated process group and SIGKILL the WHOLE group on
	// timeout; WaitDelay makes Wait return even when orphaned grandchildren
	// (`sleep 5` under a 500 ms timeout) keep the pipes open.
	workspace.HardenCommand(cmd)
	buf := workspace.NewBoundedBuffer(maxBashMemoryBytes)
	cmd.Stdout = buf
	cmd.Stderr = buf
	runErr := cmd.Run()

	exit := 0
	timedOut := false
	if runErr != nil {
		if ee, ok := runErr.(*exec.ExitError); ok {
			exit = ee.ExitCode()
			// A group-SIGKILL surfaces as ExitError with code -1.
			if runCtx.Err() == context.DeadlineExceeded {
				exit = 124
				timedOut = true
			}
		} else if runCtx.Err() == context.DeadlineExceeded {
			exit = 124
			timedOut = true
		} else {
			return fmt.Sprintf("Error: %v", runErr)
		}
	}
	if timedOut {
		buf.WriteString("\n[command timed out]")
	}
	out := strings.TrimRight(buf.String()+buf.TruncationNote(), "\r\n")
	if out == "" {
		out = "(no output)"
	}
	if len(out) > maxToolOutputBytes {
		out = out[:maxToolOutputBytes] + fmt.Sprintf("\n…[truncated %d bytes]", len(out)-maxToolOutputBytes)
	}
	if exit != 0 {
		return fmt.Sprintf("[exit code %d]\n%s", exit, out)
	}
	return out
}

// toolRead dumps a jail-resolved file with line numbers.
func (s *Service) toolRead(wsRoot string, in toolInput) string {
	path, err := s.resolveToolPath(wsRoot, in.str("path"))
	if err != nil {
		return "Error: " + err.Error()
	}
	fi, err := os.Stat(path)
	if err != nil {
		return fmt.Sprintf("Error: file not found: %s", in.str("path"))
	}
	if fi.IsDir() {
		return fmt.Sprintf("Error: %s is a directory (use glob to list it)", in.str("path"))
	}
	if fi.Size() > maxReadBytes {
		return fmt.Sprintf("Error: file is %.1f MB — too large; read it in chunks or use grep", float64(fi.Size())/(1024*1024))
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return "Error: " + err.Error()
	}
	if bytes.IndexByte(raw, 0) >= 0 {
		return "Error: binary file — cannot read as text"
	}

	offset := in.intVal("offset")
	if offset < 1 {
		offset = 1
	}
	limit := in.intVal("limit")
	if limit <= 0 {
		limit = 500
	}
	if limit > 2000 {
		limit = 2000
	}

	var b strings.Builder
	line := 0
	truncated := false
	for _, ln := range strings.Split(string(raw), "\n") {
		line++
		if line < offset {
			continue
		}
		if line-offset >= limit {
			truncated = true
			break
		}
		if b.Len() > maxToolOutputBytes {
			truncated = true
			break
		}
		fmt.Fprintf(&b, "%6d\t%s\n", line, ln)
	}
	out := strings.TrimRight(b.String(), "\n")
	if truncated {
		out += "\n…[more lines remain — continue with offset]"
	}
	if out == "" {
		return "(empty file)"
	}
	return out
}

// toolWrite creates/overwrites a jail-resolved file atomically.
func (s *Service) toolWrite(wsRoot string, in toolInput) string {
	path, err := s.resolveToolPath(wsRoot, in.str("path"))
	if err != nil {
		return "Error: " + err.Error()
	}
	content := in.str("content")
	if len(content) > maxReadBytes {
		return "Error: content exceeds 256 KB write limit"
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return "Error: " + err.Error()
	}
	if err := os.WriteFile(path, []byte(content), 0o644); err != nil {
		return "Error: " + err.Error()
	}
	return fmt.Sprintf("Wrote %d bytes to %s", len(content), relTo(wsRoot, path))
}

// toolEdit performs exact-string replacement inside a jail-resolved file.
func (s *Service) toolEdit(wsRoot string, in toolInput) string {
	path, err := s.resolveToolPath(wsRoot, in.str("path"))
	if err != nil {
		return "Error: " + err.Error()
	}
	oldStr := in.str("old_string")
	newStr := in.str("new_string")
	if oldStr == "" {
		return "Error: old_string must not be empty"
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return fmt.Sprintf("Error: cannot read %s: %v", in.str("path"), err)
	}
	content := string(raw)
	count := strings.Count(content, oldStr)
	if count == 0 {
		return "Error: old_string not found in file — read the file first and copy the text exactly"
	}
	if count > 1 && !in.boolVal("replace_all") {
		return fmt.Sprintf("Error: old_string matches %d times — provide more surrounding context or set replace_all=true", count)
	}
	replaced := strings.ReplaceAll(content, oldStr, newStr)
	if err := os.WriteFile(path, []byte(replaced), 0o644); err != nil {
		return "Error: " + err.Error()
	}
	return fmt.Sprintf("Edited %s (%d replacement(s))", relTo(wsRoot, path), count)
}

// toolGlob walks the workspace matching a **-aware glob, newest first.
func (s *Service) toolGlob(wsRoot string, in toolInput) string {
	pattern := strings.TrimSpace(in.str("pattern"))
	if pattern == "" {
		return "Error: glob tool requires \"pattern\""
	}
	re, err := globToRegexp(pattern)
	if err != nil {
		return fmt.Sprintf("Error: invalid pattern: %v", err)
	}
	var matches []string
	var mtimes = map[string]int64{}
	_ = filepath.WalkDir(wsRoot, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		if d.IsDir() {
			if p != wsRoot && workspace.SkippedDir(d.Name()) {
				return filepath.SkipDir
			}
			return nil
		}
		// P1-1: symlink targets can live outside the workspace jail; a
		// name-only listing is fine, but never report outside paths as
		// if they were workspace files. Skip symlink entries entirely.
		if workspace.IsSymlinkEntry(d) {
			return nil
		}
		rel, rerr := filepath.Rel(wsRoot, p)
		if rerr != nil {
			return nil
		}
		if re.MatchString(rel) {
			matches = append(matches, rel)
			if fi, ierr := d.Info(); ierr == nil {
				mtimes[p] = fi.ModTime().UnixMilli()
			}
		}
		return nil
	})
	if len(matches) == 0 {
		return fmt.Sprintf("No files match %q", pattern)
	}
	sort.Slice(matches, func(i, j int) bool {
		if mtimes[filepath.Join(wsRoot, matches[i])] != mtimes[filepath.Join(wsRoot, matches[j])] {
			return mtimes[filepath.Join(wsRoot, matches[i])] > mtimes[filepath.Join(wsRoot, matches[j])]
		}
		return matches[i] < matches[j]
	})
	if len(matches) > maxGlobMatches {
		matches = matches[:maxGlobMatches]
		return strings.Join(matches, "\n") + fmt.Sprintf("\n…[%d more omitted]", maxGlobMatches)
	}
	return strings.Join(matches, "\n")
}

// toolGrep regex-searches workspace text files, skipping heavy directories.
func (s *Service) toolGrep(wsRoot string, in toolInput) string {
	pattern := strings.TrimSpace(in.str("pattern"))
	if pattern == "" {
		return "Error: grep tool requires \"pattern\""
	}
	re, err := regexp.Compile(pattern)
	if err != nil {
		return fmt.Sprintf("Error: invalid regex: %v", err)
	}
	nameFilter := strings.TrimSpace(in.str("glob"))
	var nameRe *regexp.Regexp
	if nameFilter != "" {
		nameRe, err = globToRegexp(nameFilter)
		if err != nil {
			return fmt.Sprintf("Error: invalid glob: %v", err)
		}
	}

	var b strings.Builder
	matches := 0
	filesScanned := 0
	_ = filepath.WalkDir(wsRoot, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		if d.IsDir() {
			if p != wsRoot && workspace.SkippedDir(d.Name()) {
				return filepath.SkipDir
			}
			return nil
		}
		// P1-1: never read symlinked entries — os.ReadFile follows the
		// link and would leak content from outside the workspace jail.
		if workspace.IsSymlinkEntry(d) {
			return nil
		}
		if nameRe != nil && !nameRe.MatchString(d.Name()) {
			return nil
		}
		fi, ierr := d.Info()
		if ierr != nil || fi.Size() > 512<<10 {
			return nil
		}
		raw, rerr := os.ReadFile(p)
		if rerr != nil || bytes.IndexByte(raw, 0) >= 0 {
			return nil
		}
		filesScanned++
		rel, _ := filepath.Rel(wsRoot, p)
		for i, ln := range strings.Split(string(raw), "\n") {
			if re.MatchString(ln) {
				matches++
				line := strings.TrimSpace(ln)
				if len(line) > 240 {
					line = line[:240] + "…"
				}
				fmt.Fprintf(&b, "%s:%d:%s\n", rel, i+1, line)
				if matches >= maxGrepMatches {
					return filepath.SkipAll
				}
			}
		}
		return nil
	})
	if matches == 0 {
		return fmt.Sprintf("No matches for %q (scanned %d files)", pattern, filesScanned)
	}
	out := b.String()
	if matches >= maxGrepMatches {
		out += fmt.Sprintf("…[stopped at %d matches]", maxGrepMatches)
	}
	return strings.TrimRight(out, "\n")
}

// todoList carries the run's checklist between todo_write calls.
type todoList struct {
	items []string // pre-rendered checklist lines
}

// toolTodoWrite renders the checklist the model should see back.
func toolTodoWrite(in toolInput, todos *todoList) string {
	arr, ok := in["todos"].([]any)
	if !ok {
		return "Error: todos must be an array of {content, status}"
	}
	if len(arr) > maxTodoItems {
		return fmt.Sprintf("Error: todo list is capped at %d items", maxTodoItems)
	}
	var b strings.Builder
	for _, item := range arr {
		m, ok := item.(map[string]any)
		if !ok {
			continue
		}
		content, _ := m["content"].(string)
		status, _ := m["status"].(string)
		content = strings.TrimSpace(content)
		if content == "" {
			continue
		}
		switch strings.ToLower(status) {
		case "completed":
			fmt.Fprintf(&b, "[x] %s\n", content)
		case "in_progress":
			fmt.Fprintf(&b, "[>] %s\n", content)
		default:
			fmt.Fprintf(&b, "[ ] %s\n", content)
		}
	}
	out := strings.TrimRight(b.String(), "\n")
	if out == "" {
		return "Error: no valid todo items"
	}
	todos.items = strings.Split(out, "\n")
	return "Checklist updated:\n" + out
}

// resolveToolPath jail-resolves a tool path against the workspace root.
func (s *Service) resolveToolPath(wsRoot, requested string) (string, error) {
	req := strings.TrimSpace(requested)
	if req == "" {
		return "", fmt.Errorf("path is required")
	}
	// Prefer the workspace-rooted jail for the agent (paths relative to the
	// active workspace); absolute paths inside the app-private home pass via
	// the shared jail resolver.
	target := req
	if !filepath.IsAbs(target) {
		target = filepath.Join(wsRoot, target)
	}
	if resolved, err := s.Workspace.JailResolve(target); err == nil {
		return resolved, nil
	}
	return "", fmt.Errorf("path %q is outside the private app directory", requested)
}

func relTo(root, path string) string {
	if rel, err := filepath.Rel(root, path); err == nil && rel != "" {
		return rel
	}
	return path
}

// globToRegexp converts a shell-style glob (**, *, ?) into a regexp over
// slash-separated relative paths.
func globToRegexp(pattern string) (*regexp.Regexp, error) {
	var b strings.Builder
	b.WriteString("^")
	for i := 0; i < len(pattern); i++ {
		c := pattern[i]
		switch c {
		case '*':
			if i+1 < len(pattern) && pattern[i+1] == '*' {
				// "**" crosses directory separators
				if i+2 < len(pattern) && pattern[i+2] == '/' {
					b.WriteString("(?:.*/)?")
					i += 2
				} else {
					b.WriteString(".*")
					i++
				}
			} else {
				b.WriteString("[^/]*")
			}
		case '?':
			b.WriteString("[^/]")
		case '.', '+', '(', ')', '|', '^', '$', '[', ']', '{', '}', '\\':
			b.WriteString("\\")
			b.WriteByte(c)
		default:
			b.WriteByte(c)
		}
	}
	b.WriteString("$")
	return regexp.Compile(b.String())
}
