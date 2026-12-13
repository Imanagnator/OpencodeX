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

	"opencodex-bridge/pkg/cloudws"
	"opencodex-bridge/pkg/swarm"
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
		{
			Name: "close_app",
			Description: "Request OpencodeX to close (mode=\"full\" stops the app cleanly after a 5s user-cancellable countdown; " +
				"mode=\"minimize\" sends the UI to the background while keeping local background jobs alive). " +
				"Use when a task is completely finished or the user asks you to close/sleep the app. Respects the user's App Settings permission.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"reason": map[string]any{"type": "string", "description": "Short plain-English reason shown to the user"},
					"mode":   map[string]any{"type": "string", "description": "full | minimize (default full)"},
				},
				"required": []string{"reason"},
			},
		},
		{
			Name: "agent_clock_schedule",
			Description: "Schedule an Agent Clock alarm to wake you up later and automatically send yourself a saved prompt. " +
				"By default (session_target=\"same_session\"), it wakes and resumes THIS exact session so you continue completing your task. " +
				"Pass session_target=\"new_session\" (with optional session_title) to spawn a separate named session for an independent scheduled task. " +
				"Use sleep_mode=\"deep_sleep\" for cloud/Git/CI checks so OpencodeX can close completely and wake silently on time. " +
				"Use sleep_mode=\"light_sleep\" with watch_job_id when waiting on a local background job.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"delay_minutes":    map[string]any{"type": "integer", "description": "Minutes until alarm wake-up (1 to 10080). Required unless watch_job_id is set."},
					"prompt":           map[string]any{"type": "string", "description": "Exact prompt sent to you automatically when the Agent Clock wakes up"},
					"label":            map[string]any{"type": "string", "description": "Short display label for the Agent Clock list"},
					"sleep_mode":       map[string]any{"type": "string", "description": "deep_sleep (close app fully) | light_sleep (keep background job alive)"},
					"session_target":   map[string]any{"type": "string", "description": "same_session (default: resume this session) | new_session (start a fresh separate session)"},
					"session_title":    map[string]any{"type": "string", "description": "Optional custom session name when session_target is new_session"},
					"watch_job_id":     map[string]any{"type": "string", "description": "Optional background job ID from background_job(action=start) to wake on completion"},
					"close_after_wake": map[string]any{"type": "boolean", "description": "Optional hint to close/sleep again after wake-up completes"},
				},
				"required": []string{"prompt"},
			},
		},
		{
			Name: "background_job",
			Description: "Start, check, list, or kill a detached long-running local command inside the workspace (keeps running in Light Sleep while the user uses other apps). " +
				"Pass wake_prompt with action=\"start\" to automatically wake the AI the instant the command finishes.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"action":               map[string]any{"type": "string", "description": "start | status | list | kill"},
					"command":              map[string]any{"type": "string", "description": "Shell command to run (required for action=start)"},
					"job_id":               map[string]any{"type": "string", "description": "Job ID (required for status or kill)"},
					"wake_prompt":          map[string]any{"type": "string", "description": "Optional prompt to auto-send when this background job finishes"},
					"wake_label":           map[string]any{"type": "string", "description": "Short label shown in the Agent Clock & notification"},
					"backup_delay_minutes": map[string]any{"type": "integer", "description": "Optional backup timer in minutes (default 15) if you also want a timed check"},
					"session_target":       map[string]any{"type": "string", "description": "same_session (default) | new_session"},
					"session_title":        map[string]any{"type": "string", "description": "Optional custom session title when session_target=new_session"},
				},
				"required": []string{"action"},
			},
		},
		{
			Name: "swarm_dispatch",
			Description: "Delegate one task to the local Agent Swarm multi-bot pool so bots execute, take notes, auto-adjust on failures, and self-learn at $0 AI cost while you sleep. " +
				"Only wakes you up if all retries and adjustments hit a true dead end (sending you every attempt and bot note). " +
				"You may omit commands and pass only a plain-English goal to reuse previously learned Playbook patterns automatically.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"title":            map[string]any{"type": "string", "description": "Short human-readable task title"},
					"goal":             map[string]any{"type": "string", "description": "Plain-English task goal (auto-matched against learned Playbook)"},
					"commands":         map[string]any{"type": "array", "items": map[string]any{"type": "string"}, "description": "Optional ordered list of primary + fallback shell commands"},
					"verify_command":   map[string]any{"type": "string", "description": "Optional verification command that MUST exit 0 after the task command succeeds"},
					"max_retries":      map[string]any{"type": "integer", "description": "Max attempts before dead-end escalation (default 5, max 10)"},
					"wake_on_dead_end": map[string]any{"type": "boolean", "description": "Wake AI with full bot notes if task hits dead end (default true)"},
					"wake_on_complete": map[string]any{"type": "boolean", "description": "Also wake AI on success (default false to minimize AI cost)"},
					"session_target":   map[string]any{"type": "string", "description": "same_session (default) | new_session"},
					"session_title":    map[string]any{"type": "string", "description": "Optional session name when session_target=new_session"},
				},
				"required": []string{"goal"},
			},
		},
		{
			Name:        "swarm_status",
			Description: "Inspect the Agent Swarm Engine: live worker bots, active/completed/dead-end tasks with attempt notes, learned DO Playbook patterns, DON'T avoid rules, and AI cost savings.",
			Schema: map[string]any{
				"type":       "object",
				"properties": map[string]any{},
			},
		},
		{
			Name: "swarm_learn",
			Description: "Teach the Agent Swarm Engine a working DO pattern (for plain-English future reuse or error recovery), a structured code/shell recipe, a DO-NOT-DO anti-pattern to skip, or a brief technical field note.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"kind":                  map[string]any{"type": "string", "description": "do | dont | recipe | note"},
					"recipe_kind":           map[string]any{"type": "string", "description": "file_edit | file_write | shell_recipe (when kind=recipe)"},
					"title":                 map[string]any{"type": "string", "description": "Short pattern or recipe title"},
					"triggers":              map[string]any{"type": "array", "items": map[string]any{"type": "string"}, "description": "Plain-English keywords that should trigger this pattern"},
					"command":               map[string]any{"type": "string", "description": "Shell command to learn (do/recipe) or block (dont)"},
					"file_path":             map[string]any{"type": "string", "description": "Workspace-relative file path (when kind=recipe)"},
					"old_snippet":           map[string]any{"type": "string", "description": "Exact old code snippet replaced (max 400 bytes, for file_edit recipes)"},
					"new_snippet":           map[string]any{"type": "string", "description": "Exact new code snippet written (max 500 bytes, for file_edit/file_write recipes)"},
					"verify_command":        map[string]any{"type": "string", "description": "Verification command proving the recipe works (e.g. ./gradlew testDebugUnitTest)"},
					"why_note":              map[string]any{"type": "string", "description": "Optional 1-line technical rationale (max 140 chars, no prose)"},
					"fixes_error_signature": map[string]any{"type": "string", "description": "Optional specific error signature this DO/recipe pattern fixes (never generic exit_N)"},
					"error_signature":       map[string]any{"type": "string", "description": "Optional error signature for a DON'T rule or recipe"},
					"reason":                map[string]any{"type": "string", "description": "Concise technical reason (no prose)"},
				},
				"required": []string{"kind"},
			},
		},
		{
			Name:        "swarm_search",
			Description: "Fast, $0-cost local search across the Agent Swarm Playbook, Structured Technical Recipes, DO-NOT-DO AvoidRules, and Field Notes. Use this instead of dumping full swarm state when looking up prior fixes or commands.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"query": map[string]any{"type": "string", "description": "Keywords, file path, error signature, or plain-English goal to search"},
					"limit": map[string]any{"type": "integer", "description": "Max hits per category (default 5, max 20)"},
				},
				"required": []string{"query"},
			},
		},
		{
			Name:        "cloud_status",
			Description: "Inspect the connected OpencodeX Cloud Workspace (local scoped proxy status, masked workspace ID, recent GitHub Actions build runs). Never exposes raw credentials or repo names.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"refresh_runs": map[string]any{"type": "boolean", "description": "If true, fetch the latest GitHub Actions build runs from the cloud workspace"},
				},
			},
		},
		{
			Name:        "cloud_push",
			Description: "Push local workspace source code (including .github/workflows/*.yml) to the connected Cloud Workspace via the local scoped proxy to compile heavy apps on GitHub Actions. Automatically blocks secret files (.env, keystores, PATs).",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"dir":     map[string]any{"type": "string", "description": "Optional workspace-relative subdirectory to push (defaults to workspace root)"},
					"message": map[string]any{"type": "string", "description": "Commit message for this cloud build upload"},
				},
			},
		},
		{
			Name:        "cloud_dispatch",
			Description: "Trigger a GitHub Actions workflow inside the Cloud Workspace (for compiling APKs, heavy binaries, or test suites in the cloud).",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"workflow": map[string]any{"type": "string", "description": "Workflow filename (e.g. build.yml). Leave empty to auto-pick the first workflow."},
					"ref":      map[string]any{"type": "string", "description": "Branch ref (default main)"},
				},
			},
		},
		{
			Name:        "cloud_pull",
			Description: "Download source code and compiled GitHub Actions build artifacts (APKs/zips/binaries) from the Cloud Workspace into the phone's local workspace (cloud_source/ & cloud_builds/). Set auto_clean=true to purge cloud repo contents & history right after downloading while keeping the workspace connected.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"run_id":     map[string]any{"type": "integer", "description": "Optional workflow run ID (0 = latest completed run)"},
					"source_dir": map[string]any{"type": "string", "description": "Optional local directory for pulled source (default workspace/cloud_source)"},
					"auto_clean": map[string]any{"type": "boolean", "description": "If true, wipe cloud repo contents & workflow runs immediately after pulling locally"},
				},
			},
		},
		{
			Name:        "cloud_clean",
			Description: "Purge ALL files, git history (orphan root commit), and completed workflow runs inside the Cloud Workspace repo while keeping the Cloud Workspace connected for future builds. Pass pull_first=true to download source + artifacts locally before wiping.",
			Schema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"pull_first": map[string]any{"type": "boolean", "description": "Download source and latest build artifacts to local workspace before wiping the cloud repo"},
					"source_dir": map[string]any{"type": "string", "description": "Optional local directory when pull_first=true"},
				},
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

func (in toolInput) strSlice(key string) []string {
	arr, ok := in[key].([]any)
	if !ok {
		return nil
	}
	out := make([]string, 0, len(arr))
	for _, item := range arr {
		if s, ok := item.(string); ok && strings.TrimSpace(s) != "" {
			out = append(out, strings.TrimSpace(s))
		}
	}
	return out
}

// runTool executes one tool call inside the jail and returns the text that
// goes back to the model as the tool_result content.
func (s *Service) runTool(ctx context.Context, wsRoot string, name string, rawInput jsonish, todos *todoList) string {
	out, _ := s.runToolWithControl(ctx, wsRoot, name, rawInput, todos)
	return out
}

func (s *Service) runToolWithControl(ctx context.Context, wsRoot string, name string, rawInput jsonish, todos *todoList) (string, *workspace.ControlEvent) {
	input := normalizeInput(rawInput)
	switch name {
	case "bash":
		return s.toolBash(ctx, wsRoot, input), nil
	case "read":
		return s.toolRead(wsRoot, input), nil
	case "write":
		return s.toolWrite(wsRoot, input), nil
	case "edit":
		return s.toolEdit(wsRoot, input), nil
	case "glob":
		return s.toolGlob(wsRoot, input), nil
	case "grep":
		return s.toolGrep(wsRoot, input), nil
	case "todo_write":
		return toolTodoWrite(input, todos), nil
	case "close_app":
		return s.toolCloseApp(input)
	case "agent_clock_schedule":
		return s.toolAgentClockSchedule(input)
	case "background_job":
		return s.toolBackgroundJob(wsRoot, input)
	case "swarm_dispatch":
		return s.toolSwarmDispatch(wsRoot, input), nil
	case "swarm_status":
		return s.toolSwarmStatus(), nil
	case "swarm_learn":
		return s.toolSwarmLearn(input), nil
	case "swarm_search":
		return s.toolSwarmSearch(input), nil
	case "cloud_status":
		return s.toolCloudStatus(ctx, input), nil
	case "cloud_push":
		return s.toolCloudPush(ctx, wsRoot, input), nil
	case "cloud_dispatch":
		return s.toolCloudDispatch(ctx, input), nil
	case "cloud_pull":
		return s.toolCloudPull(ctx, wsRoot, input), nil
	case "cloud_clean":
		return s.toolCloudClean(ctx, wsRoot, input), nil
	default:
		return fmt.Sprintf("Error: unknown tool %q", name), nil
	}
}

func (s *Service) toolCloseApp(in toolInput) (string, *workspace.ControlEvent) {
	reason := strings.TrimSpace(in.str("reason"))
	if reason == "" {
		reason = "Task completed"
	}
	mode := strings.ToLower(strings.TrimSpace(in.str("mode")))
	if mode == "" {
		mode = "full"
	}
	if mode != "full" && mode != "minimize" {
		return "Error: mode must be \"full\" or \"minimize\"", nil
	}
	ev := workspace.ControlEvent{
		Action: "close_app",
		Reason: reason,
		Mode:   mode,
	}
	if s.Control != nil {
		ev = s.Control.Publish(ev)
	}
	return fmt.Sprintf("Requested app %s close (%s). The Android app will honor it if AI app-close is enabled (with a 5s cancel countdown).", mode, reason), &ev
}

func (s *Service) toolAgentClockSchedule(in toolInput) (string, *workspace.ControlEvent) {
	prompt := strings.TrimSpace(in.str("prompt"))
	if prompt == "" {
		return "Error: agent_clock_schedule requires a non-empty \"prompt\"", nil
	}
	delay := in.intVal("delay_minutes")
	jobID := strings.TrimSpace(in.str("watch_job_id"))
	if delay < 1 && jobID == "" {
		return "Error: provide delay_minutes >= 1 or a watch_job_id", nil
	}
	if delay > 10080 {
		return "Error: delay_minutes cannot exceed 10080 (7 days)", nil
	}
	mode := strings.ToLower(strings.TrimSpace(in.str("sleep_mode")))
	if mode == "" {
		if jobID != "" {
			mode = "light_sleep"
		} else {
			mode = "deep_sleep"
		}
	}
	if mode != "deep_sleep" && mode != "light_sleep" {
		return "Error: sleep_mode must be \"deep_sleep\" or \"light_sleep\"", nil
	}
	label := strings.TrimSpace(in.str("label"))
	if label == "" {
		label = "Agent Clock"
	}
	sessionTarget := strings.ToLower(strings.TrimSpace(in.str("session_target")))
	switch sessionTarget {
	case "", "same", "same_session", "current", "continue":
		sessionTarget = "same_session"
	case "new", "new_session", "new-session", "separate", "fresh":
		sessionTarget = "new_session"
	default:
		return "Error: session_target must be \"same_session\" or \"new_session\"", nil
	}
	sessionTitle := strings.TrimSpace(in.str("session_title"))
	ev := workspace.ControlEvent{
		Action:         "schedule_clock",
		Mode:           mode,
		Label:          label,
		Prompt:         prompt,
		DelayMinutes:   delay,
		JobID:          jobID,
		CloseAfterWake: in.boolVal("close_after_wake"),
		SessionTarget:  sessionTarget,
		SessionTitle:   sessionTitle,
	}
	if s.Control != nil {
		ev = s.Control.Publish(ev)
	}
	return fmt.Sprintf("Scheduled Agent Clock %q (mode=%s, delay=%dm, session=%s, title=%q, watch_job=%s). You may now summarize and finish your turn.", label, mode, delay, sessionTarget, sessionTitle, jobID), &ev
}

func (s *Service) toolBackgroundJob(wsRoot string, in toolInput) (string, *workspace.ControlEvent) {
	if s.Control == nil {
		return "Error: background job runner is unavailable in this bridge instance", nil
	}
	action := strings.ToLower(strings.TrimSpace(in.str("action")))
	switch action {
	case "start":
		cmdStr := strings.TrimSpace(in.str("command"))
		if cmdStr == "" {
			return "Error: background_job action=start requires \"command\"", nil
		}
		wakePrompt := strings.TrimSpace(in.str("wake_prompt"))
		wakeLabel := strings.TrimSpace(in.str("wake_label"))
		if wakeLabel == "" {
			wakeLabel = cmdStr
			if len(wakeLabel) > 48 {
				wakeLabel = wakeLabel[:48] + "…"
			}
		}
		job, err := s.Control.StartJob(cmdStr, wsRoot, wakePrompt, wakeLabel, 60)
		if err != nil {
			return "Error: " + err.Error(), nil
		}
		var ctl *workspace.ControlEvent
		if wakePrompt != "" {
			backup := in.intVal("backup_delay_minutes")
			if backup < 0 {
				backup = 0
			}
			sessionTarget := strings.ToLower(strings.TrimSpace(in.str("session_target")))
			if sessionTarget != "new_session" && sessionTarget != "new" && sessionTarget != "separate" {
				sessionTarget = "same_session"
			} else {
				sessionTarget = "new_session"
			}
			ev := s.Control.Publish(workspace.ControlEvent{
				Action:        "schedule_clock",
				Mode:          "light_sleep",
				Label:         wakeLabel,
				Prompt:        wakePrompt,
				DelayMinutes:  backup,
				JobID:         job.ID,
				Command:       cmdStr,
				SessionTarget: sessionTarget,
				SessionTitle:  strings.TrimSpace(in.str("session_title")),
			})
			ctl = &ev
		}
		return fmt.Sprintf("Started background job %s in %s: %s (status=%s). Use action=status with job_id=%q to inspect or let Light Sleep wake you automatically when it finishes.", job.ID, job.Dir, job.Command, job.Status, job.ID), ctl
	case "status":
		id := strings.TrimSpace(in.str("job_id"))
		job, ok := s.Control.GetJob(id)
		if !ok {
			return fmt.Sprintf("Error: job %q not found", id), nil
		}
		return fmt.Sprintf("job=%s status=%s exit=%d duration=%dms\ncommand=%s\noutput_tail:\n%s", job.ID, job.Status, job.ExitCode, job.DurationMs, job.Command, job.OutputTail), nil
	case "list":
		jobs := s.Control.ListJobs()
		if len(jobs) == 0 {
			return "(no background jobs)", nil
		}
		var b strings.Builder
		for _, j := range jobs {
			fmt.Fprintf(&b, "- %s [%s] exit=%d (%dms): %s\n", j.ID, j.Status, j.ExitCode, j.DurationMs, j.Command)
		}
		return b.String(), nil
	case "kill":
		id := strings.TrimSpace(in.str("job_id"))
		if !s.Control.KillJob(id) {
			return fmt.Sprintf("Error: running job %q not found", id), nil
		}
		return fmt.Sprintf("Terminated background job %s", id), nil
	default:
		return fmt.Sprintf("Error: unknown background_job action %q (use start|status|list|kill)", action), nil
	}
}

func (s *Service) toolSwarmDispatch(wsRoot string, in toolInput) string {
	if s.Swarm == nil {
		return "Error: Agent Swarm Engine is unavailable in this bridge instance"
	}
	wakeDead := true
	if raw, exists := in["wake_on_dead_end"]; exists {
		if b, ok := raw.(bool); ok {
			wakeDead = b
		}
	}
	task, err := s.Swarm.DispatchTask(swarm.DispatchTaskRequest{
		Title:          strings.TrimSpace(in.str("title")),
		Goal:           strings.TrimSpace(in.str("goal")),
		Dir:            wsRoot,
		Commands:       in.strSlice("commands"),
		VerifyCommand:  strings.TrimSpace(in.str("verify_command")),
		MaxRetries:     in.intVal("max_retries"),
		WakeOnDeadEnd:  &wakeDead,
		WakeOnComplete: in.boolVal("wake_on_complete"),
		SessionTarget:  strings.TrimSpace(in.str("session_target")),
		SessionTitle:   strings.TrimSpace(in.str("session_title")),
	})
	if err != nil {
		return "Error: " + err.Error()
	}
	return fmt.Sprintf("Dispatched Swarm task %s (%q) to multi-bot pool (max_retries=%d, wake_on_dead_end=%v, wake_on_complete=%v). Bots will execute, take notes, auto-adjust on failures, and wake you only if they hit a dead end.", task.ID, task.Title, task.MaxRetries, task.WakeOnDeadEnd, task.WakeOnComplete)
}

func (s *Service) toolSwarmStatus() string {
	if s.Swarm == nil {
		return "Error: Agent Swarm Engine is unavailable"
	}
	snap := s.Swarm.Snapshot()
	var b strings.Builder
	fmt.Fprintf(&b, "Agent Swarm (%d/%d safe bots, auto_learn=%v, bg_auto_recover=%v, state=%dB) | completed=%d recoveries=%d dead_ends=%d bg_watched=%d bg_fixed=%d playbook=%d recipes=%d avoid=%d est_ai_calls_saved=%d\n",
		snap.WorkerCount, snap.MaxSafeWorkers, snap.AutoLearnEnabled, snap.AutoRecoverBgJobs, snap.StateSizeBytes,
		snap.Metrics.TotalTasksCompleted, snap.Metrics.TotalAutoRecoveries, snap.Metrics.TotalDeadEnds,
		snap.Metrics.BackgroundJobsWatched, snap.Metrics.BackgroundJobsAutoFixed,
		len(snap.Playbook), len(snap.Recipes), len(snap.AvoidRules), snap.Metrics.EstimatedAiCallsSaved)
	for _, w := range snap.Workers {
		fmt.Fprintf(&b, "- %s [%s] done=%d fail=%d", w.Name, w.Status, w.CompletedCount, w.FailedCount)
		if w.CurrentTaskTitle != "" {
			fmt.Fprintf(&b, " task=%q", w.CurrentTaskTitle)
		}
		b.WriteString("\n")
	}
	if len(snap.Tasks) > 0 {
		b.WriteString("\nRecent tasks:\n")
		limit := len(snap.Tasks)
		if limit > 8 {
			limit = 8
		}
		for i := 0; i < limit; i++ {
			t := snap.Tasks[i]
			fmt.Fprintf(&b, "- %s [%s] %q (attempts=%d): %s\n", t.ID, t.Status, t.Title, len(t.Attempts), t.FinalNote)
		}
	}
	return b.String()
}

func (s *Service) toolSwarmLearn(in toolInput) string {
	if s.Swarm == nil {
		return "Error: Agent Swarm Engine is unavailable"
	}
	kind := strings.TrimSpace(in.str("kind"))
	triggers := in.strSlice("triggers")
	source := "ai_recorded"
	lowKind := strings.ToLower(kind)
	if lowKind == "dont" || lowKind == "don't" || lowKind == "avoid" || len(triggers) > 0 {
		source = "manual"
	}
	err := s.Swarm.Learn(swarm.LearnRequest{
		Kind:                kind,
		RecipeKind:          strings.TrimSpace(in.str("recipe_kind")),
		Title:               strings.TrimSpace(in.str("title")),
		Triggers:            triggers,
		Command:             strings.TrimSpace(in.str("command")),
		FilePath:            strings.TrimSpace(in.str("file_path")),
		OldSnippet:          in.str("old_snippet"),
		NewSnippet:          in.str("new_snippet"),
		VerifyCommand:       strings.TrimSpace(in.str("verify_command")),
		WhyNote:             strings.TrimSpace(in.str("why_note")),
		FixesErrorSignature: strings.TrimSpace(in.str("fixes_error_signature")),
		ErrorSignature:      strings.TrimSpace(in.str("error_signature")),
		Reason:              strings.TrimSpace(in.str("reason")),
		Source:              source,
	})
	if err != nil {
		return "Error: " + err.Error()
	}
	return "Saved structured learning entry into Agent Swarm Engine."
}

func (s *Service) toolSwarmSearch(in toolInput) string {
	if s.Swarm == nil {
		return "Error: Agent Swarm Engine is unavailable"
	}
	q := strings.TrimSpace(in.str("query"))
	limit := in.intVal("limit")
	if limit <= 0 {
		limit = 5
	}
	res := s.Swarm.Search(q, limit)
	var b strings.Builder
	fmt.Fprintf(&b, "Swarm Search %q -> playbook=%d recipes=%d avoid=%d notes=%d\n",
		res.Query, len(res.Playbook), len(res.Recipes), len(res.AvoidRules), len(res.Notes))
	if len(res.Playbook) > 0 {
		b.WriteString("\nDO Playbook:\n")
		for _, p := range res.Playbook {
			fmt.Fprintf(&b, "- %s (won %dx): `%s`", p.Title, p.SuccessCount, strings.Join(p.Commands, " && "))
			if p.FixesErrorSignature != "" {
				fmt.Fprintf(&b, " [fixes:%s]", p.FixesErrorSignature)
			}
			b.WriteString("\n")
		}
	}
	if len(res.Recipes) > 0 {
		b.WriteString("\nTechnical Recipes:\n")
		for _, r := range res.Recipes {
			fmt.Fprintf(&b, "- [%s] %s", r.Kind, r.Title)
			if r.FilePath != "" {
				fmt.Fprintf(&b, " (%s)", r.FilePath)
			}
			if r.Command != "" {
				fmt.Fprintf(&b, " cmd=`%s`", r.Command)
			}
			if r.VerifyCommand != "" {
				fmt.Fprintf(&b, " verify=`%s`", r.VerifyCommand)
			}
			if r.WhyNote != "" {
				fmt.Fprintf(&b, " why=%q", r.WhyNote)
			}
			b.WriteString("\n")
		}
	}
	if len(res.AvoidRules) > 0 {
		b.WriteString("\nDO-NOT-DO Rules:\n")
		for _, a := range res.AvoidRules {
			tag := ""
			if a.Immediate || a.Source == "manual" {
				tag = " [IMMEDIATE]"
			}
			fmt.Fprintf(&b, "- `%s`%s (%s)\n", a.CommandPattern, tag, a.Reason)
		}
	}
	if len(res.Notes) > 0 {
		b.WriteString("\nNotes:\n")
		for _, n := range res.Notes {
			fmt.Fprintf(&b, "- [%s] %s: %s\n", n.Kind, n.Title, n.Body)
		}
	}
	if len(res.Playbook) == 0 && len(res.Recipes) == 0 && len(res.AvoidRules) == 0 && len(res.Notes) == 0 {
		b.WriteString("(no matching Swarm memory entries)\n")
	}
	return b.String()
}

func (s *Service) toolCloudStatus(ctx context.Context, in toolInput) string {
	if s.Cloud == nil {
		return "Error: Cloud Workspace is unavailable in this bridge instance"
	}
	if in.boolVal("refresh_runs") {
		_, _ = s.Cloud.ListRuns(ctx, 8)
	}
	st := s.Cloud.Status()
	var b strings.Builder
	fmt.Fprintf(&b, "Cloud Workspace: connected=%v created=%v id=%s visibility=%s autoClean=%v proxyRunning=%v",
		st.Connected, st.WorkspaceCreated, st.WorkspaceID, st.Visibility, st.AutoClean, st.ProxyRunning)
	if st.ProxyRunning && st.ProxyPort > 0 {
		fmt.Fprintf(&b, " proxy=127.0.0.1:%d scopedKey=%s perms=%v", st.ProxyPort, st.ScopedKeyMasked, st.Permissions)
	}
	b.WriteString("\n")
	if st.LastBuildStatus != "" {
		fmt.Fprintf(&b, "Last build status: %s\n", st.LastBuildStatus)
	}
	if st.LastError != "" {
		fmt.Fprintf(&b, "Last error: %s\n", st.LastError)
	}
	if len(st.RecentRuns) > 0 {
		b.WriteString("Recent GitHub Actions runs:\n")
		for _, r := range st.RecentRuns {
			fmt.Fprintf(&b, "- run_id=%d name=%q status=%s conclusion=%s event=%s updated=%s\n",
				r.ID, r.Name, r.Status, r.Conclusion, r.Event, r.UpdatedAt)
		}
	}
	return b.String()
}

func (s *Service) toolCloudPush(ctx context.Context, wsRoot string, in toolInput) string {
	if s.Cloud == nil {
		return "Error: Cloud Workspace is unavailable"
	}
	dir := strings.TrimSpace(in.str("dir"))
	if dir == "" {
		dir = wsRoot
	} else if !filepath.IsAbs(dir) {
		dir = filepath.Join(wsRoot, dir)
	}
	res, err := s.Cloud.PushWorkspace(ctx, cloudws.PushRequest{
		Dir:     dir,
		Message: strings.TrimSpace(in.str("message")),
	})
	if err != nil {
		return "Error: " + err.Error()
	}
	out := res.Message
	if len(res.SecretsBlocked) > 0 {
		out += "\nSecrets blocked by Secret Guard: " + strings.Join(res.SecretsBlocked, ", ")
	}
	return out
}

func (s *Service) toolCloudDispatch(ctx context.Context, in toolInput) string {
	if s.Cloud == nil {
		return "Error: Cloud Workspace is unavailable"
	}
	msg, err := s.Cloud.DispatchWorkflow(ctx, cloudws.DispatchRequest{
		Workflow: strings.TrimSpace(in.str("workflow")),
		Ref:      strings.TrimSpace(in.str("ref")),
	})
	if err != nil {
		return "Error: " + err.Error()
	}
	return msg
}

func (s *Service) toolCloudPull(ctx context.Context, wsRoot string, in toolInput) string {
	if s.Cloud == nil {
		return "Error: Cloud Workspace is unavailable"
	}
	srcDir := strings.TrimSpace(in.str("source_dir"))
	if srcDir != "" && !filepath.IsAbs(srcDir) {
		srcDir = filepath.Join(wsRoot, srcDir)
	}
	res, err := s.Cloud.PullAndDownloadBuild(ctx, cloudws.PullRequest{
		RunID:     int64(in.intVal("run_id")),
		SourceDir: srcDir,
		AutoClean: in.boolVal("auto_clean"),
	})
	if err != nil {
		return "Error: " + err.Error()
	}
	var b strings.Builder
	b.WriteString(res.Message)
	if res.SourceDir != "" {
		fmt.Fprintf(&b, "\nSource dir: %s (%d files)", res.SourceDir, res.SourceFilesPulled)
	}
	if res.BuildDir != "" {
		fmt.Fprintf(&b, "\nBuild dir: %s", res.BuildDir)
	}
	if len(res.ArtifactFiles) > 0 {
		fmt.Fprintf(&b, "\nArtifacts (%d):\n- %s", len(res.ArtifactFiles), strings.Join(res.ArtifactFiles, "\n- "))
	}
	return b.String()
}

func (s *Service) toolCloudClean(ctx context.Context, wsRoot string, in toolInput) string {
	if s.Cloud == nil {
		return "Error: Cloud Workspace is unavailable"
	}
	srcDir := strings.TrimSpace(in.str("source_dir"))
	if srcDir != "" && !filepath.IsAbs(srcDir) {
		srcDir = filepath.Join(wsRoot, srcDir)
	}
	res, err := s.Cloud.CleanWorkspaceRepo(ctx, cloudws.CleanRequest{
		PullFirst: in.boolVal("pull_first"),
		SourceDir: srcDir,
	})
	if err != nil {
		return "Error: " + err.Error()
	}
	return res.Message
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
