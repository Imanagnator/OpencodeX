package harness

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"time"
)

// agent.go implements the Claude-Code-style loop: call the model -> execute
// requested tools inside the jail -> feed results back -> repeat until the
// model finishes, the turn budget runs out, or an unrecoverable error occurs.
// One HTTP request = one run; concurrent runs (two agents on two threads)
// share nothing except the tool jail.

// keyRing is the rotation pool for one run. Keys are tried in order; a
// rate-limit or auth rejection advances to the next key (the user's explicit
// request: "if one api key hits a limit, automatically use the next").
type keyRing struct {
	mu   sync.Mutex
	keys []string
	idx  int
	used int // distinct keys already tried
}

func newKeyRing(keys []string) *keyRing {
	return &keyRing{keys: keys}
}

func (k *keyRing) current() string {
	k.mu.Lock()
	defer k.mu.Unlock()
	return k.keys[k.idx]
}

func (k *keyRing) index() int {
	k.mu.Lock()
	defer k.mu.Unlock()
	return k.idx
}

func (k *keyRing) hasMore() bool {
	k.mu.Lock()
	defer k.mu.Unlock()
	return k.idx+1 < len(k.keys)
}

// rotate advances to the next key. Returns false when the pool is exhausted.
func (k *keyRing) rotate() bool {
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.idx+1 >= len(k.keys) {
		return false
	}
	k.idx++
	k.used++
	return true
}

// loopRunner carries one run's state.
type loopRunner struct {
	svc       *Service
	req       RunRequest
	keys      *keyRing
	w         http.ResponseWriter
	todos     todoList
	toolCalls int
	// onTextDelta streams assistant text to the client as it arrives.
	onTextDelta func(string)
}

func (h *loopRunner) emit(e event) {
	writeSSE(h.w, e)
}

// HandleRun streams one agent run as SSE.
func (s *Service) HandleRun(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONError(w, http.StatusMethodNotAllowed, "POST required")
		return
	}
	var req RunRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, MaxRunBodyBytes)).Decode(&req); err != nil {
		writeJSONError(w, http.StatusBadRequest, "invalid json or body too large")
		return
	}
	req.BaseURL = strings.TrimRight(strings.TrimSpace(req.BaseURL), "/")
	if req.BaseURL == "" || strings.TrimSpace(req.Model) == "" {
		writeJSONError(w, http.StatusBadRequest, "baseUrl and model are required")
		return
	}
	keys := sanitizeKeys(req.Keys)
	if len(keys) == 0 {
		writeJSONError(w, http.StatusBadRequest, "no API keys configured for this profile")
		return
	}
	maxTurns := req.MaxTurns
	if maxTurns <= 0 {
		maxTurns = DefaultMaxTurns
	}
	if maxTurns > HardMaxTurns {
		maxTurns = HardMaxTurns
	}
	// The new user message must be present; anything else is validated by the
	// provider itself (honest errors instead of silent degradation).
	if len(req.Messages) == 0 || req.Messages[len(req.Messages)-1].Role != "user" {
		writeJSONError(w, http.StatusBadRequest, "the last message must be the new user message")
		return
	}

	flusherOK := true
	if _, ok := w.(http.Flusher); !ok {
		flusherOK = false
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")
	if !flusherOK {
		writeJSONError(w, http.StatusInternalServerError, "streaming unsupported")
		return
	}
	writeSSE(w, event{Type: "run_started", Text: req.Model, MaxTurns: maxTurns, Detail: fmt.Sprintf("provider=%s keys=%d tools=%v", req.ProviderType, len(keys), req.ToolsEnabled)})

	h := &loopRunner{
		svc:  s,
		req:  req,
		keys: newKeyRing(keys),
		w:    w,
	}
	h.onTextDelta = func(delta string) {
		h.emit(event{Type: "text", Text: delta})
	}

	// The run inherits the request context: a client disconnect (user pressed
	// Stop) cancels in-flight model calls and shell commands immediately.
	ctx := r.Context()
	msgs := append([]CanonicalMessage(nil), req.Messages...)

	tools := []toolSpec(nil)
	if req.ToolsEnabled {
		tools = toolDefinitions()
	}

	type pendingCodeEdit struct {
		kind       string
		filePath   string
		oldSnippet string
		newSnippet string
	}
	userGoal := latestUserGoal(req.Messages)
	var pendingEdits []pendingCodeEdit
	flushPendingEdits := func(verifyCmd string) {
		if s.Swarm == nil || len(pendingEdits) == 0 {
			return
		}
		for _, pe := range pendingEdits {
			s.Swarm.ObserveTechRecipe(
				pe.kind,
				"",
				userGoal,
				"",
				pe.filePath,
				pe.oldSnippet,
				pe.newSnippet,
				"",
				verifyCmd,
				"",
				"ai_recorded",
			)
		}
		pendingEdits = nil
	}

	started := time.Now()
	for turn := 1; turn <= maxTurns; turn++ {
		h.emit(event{Type: "turn", Turn: turn, MaxTurns: maxTurns})
		if ctx.Err() != nil {
			h.emit(event{Type: "error", Message: "Stopped by user"})
			return
		}

		reply, err := h.callModel(ctx, msgs, tools)
		if err != nil {
			h.emit(event{Type: "error", Message: classifyUserError(err, h.keys)})
			return
		}

		// Append the assistant turn to the canonical history.
		assistant := CanonicalMessage{Role: "assistant"}
		for _, t := range reply.TextParts {
			assistant.Content = append(assistant.Content, Block{Type: "text", Text: t})
		}
		for _, tu := range reply.ToolUses {
			assistant.Content = append(assistant.Content, Block{Type: "tool_use", ID: tu.ID, Name: tu.Name, Input: tu.Input})
		}
		msgs = append(msgs, assistant)

		if len(reply.ToolUses) == 0 {
			// Final answer — flush any remaining structured edits & extract ONLY fenced shell recipes (never prose).
			replyText := reply.replyText()
			flushPendingEdits("")
			if s.Swarm != nil {
				s.Swarm.ObserveReplyRecipes(userGoal, replyText, "ai_recorded")
			}
			h.emit(event{Type: "done", Text: replyText, Turn: turn, ToolCalls: h.toolCalls, DeltaMs: time.Since(started).Milliseconds()})
			return
		}

		// Execute every requested tool, in order, feeding results back.
		var results []Block
		for _, tu := range reply.ToolUses {
			h.toolCalls++
			input := map[string]any{}
			if len(tu.Input) > 0 {
				_ = json.Unmarshal(tu.Input, &input)
			}
			h.emit(event{Type: "tool_call", ID: tu.ID, Name: tu.Name, Input: input})
			toolStart := time.Now()
			output, ctlEvent := s.runToolWithControl(ctx, s.workspaceRoot(req), tu.Name, input, &h.todos)
			toolDurMs := time.Since(toolStart).Milliseconds()
			isErr := strings.HasPrefix(output, "Error:")
			if s.Swarm != nil {
				switch tu.Name {
				case "bash":
					if cmdStr, ok := input["command"].(string); ok && strings.TrimSpace(cmdStr) != "" {
						s.Swarm.ObserveAIExecution(userGoal, cmdStr, output, isErr, toolDurMs)
						if !isErr && len(pendingEdits) > 0 {
							flushPendingEdits(cmdStr)
						}
					}
				case "edit":
					if !isErr {
						p, _ := input["path"].(string)
						oldS, _ := input["old_string"].(string)
						newS, _ := input["new_string"].(string)
						if strings.TrimSpace(p) != "" && strings.TrimSpace(oldS) != "" && strings.TrimSpace(newS) != "" {
							pendingEdits = append(pendingEdits, pendingCodeEdit{
								kind:       "file_edit",
								filePath:   strings.TrimSpace(p),
								oldSnippet: oldS,
								newSnippet: newS,
							})
						}
					}
				case "write":
					if !isErr {
						p, _ := input["path"].(string)
						c, _ := input["content"].(string)
						// Only record compact config/script writes (<= 500 bytes) to prevent JSON bloat.
						if strings.TrimSpace(p) != "" && len(c) > 0 && len(c) <= 500 {
							pendingEdits = append(pendingEdits, pendingCodeEdit{
								kind:       "file_write",
								filePath:   strings.TrimSpace(p),
								newSnippet: c,
							})
						}
					}
				}
			}
			if ctx.Err() != nil {
				h.emit(event{Type: "error", Message: "Stopped by user"})
				return
			}
			h.emit(event{Type: "tool_result", ID: tu.ID, Name: tu.Name, Output: truncateToolOutput(output), IsError: isErr, DeltaMs: toolDurMs})
			if ctlEvent != nil {
				h.emit(event{Type: "app_control", Control: ctlEvent})
			}
			results = append(results, Block{Type: "tool_result", ToolUseID: tu.ID, Content: output, IsError: isErr})
		}
		msgs = append(msgs, CanonicalMessage{Role: "user", Content: results})
	}

	// Turn budget exhausted — tell the model's side honestly.
	h.emit(event{Type: "error", Message: fmt.Sprintf("Reached the %d-turn limit before the agent finished. Send \"continue\" to resume it.", maxTurns)})
}

// workspaceRoot resolves the tool jail root for this run: the app's active
// workspace when provided, else the bridge's default workspace dir.
func (s *Service) workspaceRoot(req RunRequest) string {
	if req.Workspace != "" {
		if resolved, err := s.Workspace.JailResolve(req.Workspace); err == nil {
			return resolved
		}
	}
	if resolved, err := s.Workspace.JailResolve(""); err == nil {
		return resolved
	}
	return "."
}

// classifyUserError converts provider failures into an honest user-facing
// message that names the key pool state when relevant.
func classifyUserError(err error, ring *keyRing) string {
	msg := err.Error()
	class := classifyFailure(err)
	switch class {
	case failRateLimit:
		if ring.hasMore() {
			return msg
		}
		return fmt.Sprintf("All %d API keys hit rate limits — add more keys in the BYOAK harness settings or wait for the limit to reset. Last error: %s", len(ring.keys), msg)
	case failAuth:
		if ring.hasMore() {
			return msg
		}
		return fmt.Sprintf("All %d API keys were rejected as invalid — check the keys in the BYOAK harness settings. Last error: %s", len(ring.keys), msg)
	default:
		return msg
	}
}

// truncateToolOutput caps tool_result text sent to the client card.
func truncateToolOutput(s string) string {
	if len(s) <= maxToolOutputBytes {
		return s
	}
	return s[:maxToolOutputBytes] + fmt.Sprintf("…[truncated, %d total bytes]", len(s))
}

// latestUserGoal extracts the most recent plain-text user request from the
// conversation so passive Swarm learning tags commands with meaningful triggers.
func latestUserGoal(msgs []CanonicalMessage) string {
	for i := len(msgs) - 1; i >= 0; i-- {
		if msgs[i].Role != "user" {
			continue
		}
		var parts []string
		for _, blk := range msgs[i].Content {
			if blk.Type == "text" && strings.TrimSpace(blk.Text) != "" {
				parts = append(parts, strings.TrimSpace(blk.Text))
			}
		}
		if len(parts) > 0 {
			joined := strings.Join(parts, " ")
			if len(joined) > 160 {
				return joined[:160]
			}
			return joined
		}
	}
	return ""
}
