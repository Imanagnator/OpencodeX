package harness

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"opencodex-bridge/pkg/workspace"
)

// newTestService builds a harness Service over a temporary jail that mirrors
// the bridge's layout (HomeDir jail + WorkspaceDir default).
func newTestService(t *testing.T) (*Service, string) {
	t.Helper()
	home := t.TempDir()
	ws := filepath.Join(home, "workspace")
	if err := os.MkdirAll(ws, 0o755); err != nil {
		t.Fatal(err)
	}
	svc := &workspace.Service{PrefixDir: t.TempDir(), HomeDir: home, WorkspaceDir: ws}
	return &Service{Workspace: svc}, ws
}

// ── key rotation & classification ────────────────────────────────────────────

func TestClassifyFailure(t *testing.T) {
	cases := []struct {
		err  error
		want failureClass
	}{
		{requestError(429, `{"error":{"type":"rate_limit_error","message":"Number of requests too high"}}`), failRateLimit},
		{requestError(401, `{"error":{"type":"authentication_error","message":"invalid x-api-key"}}`), failAuth},
		{requestError(403, `{"error":{"message":"invalid api key"}}`), failAuth},
		{requestError(400, `{"error":{"type":"invalid_request_error","message":"max_tokens is too large"}}`), failPermanent},
		{requestError(500, `overloaded`), failPermanent},
		{fmt.Errorf("rate limit exceeded for model"), failRateLimit},
	}
	for i, c := range cases {
		if got := classifyFailure(c.err); got != c.want {
			t.Errorf("case %d: got %q want %q (err=%v)", i, got, c.want, c.err)
		}
	}
}

func TestKeyRingRotation(t *testing.T) {
	ring := newKeyRing([]string{"a", "b", "c"})
	if ring.current() != "a" {
		t.Fatal("expected first key")
	}
	if !ring.hasMore() || !ring.rotate() {
		t.Fatal("expected rotation to b")
	}
	if ring.current() != "b" {
		t.Fatalf("expected b, got %s", ring.current())
	}
	_ = ring.rotate()
	if ring.hasMore() {
		t.Fatal("pool should be exhausted")
	}
	if ring.rotate() {
		t.Fatal("rotation past the last key must fail")
	}
}

func TestSanitizeKeys(t *testing.T) {
	got := sanitizeKeys([]string{"  k1 ", "", "k1", "k2", "k3", "k4", "k5", "k6", "k7", "k8", "k9", "k10", "k11", "k12", "k13"})
	if len(got) != MaxKeysPerRun {
		t.Fatalf("expected cap %d, got %d", MaxKeysPerRun, len(got))
	}
	if got[0] != "k1" || got[1] != "k2" {
		t.Fatalf("trim/dedup failed: %v", got)
	}
}

// ── native tools ─────────────────────────────────────────────────────────────

func TestToolReadWriteBarrier(t *testing.T) {
	svc, ws := newTestService(t)
	out := svc.toolWrite(ws, toolInput{"path": "src/main.go", "content": "package main\n\nfunc main() {}\n"})
	if !strings.Contains(out, "Wrote") {
		t.Fatalf("write failed: %s", out)
	}
	read := svc.toolRead(ws, toolInput{"path": "src/main.go"})
	if !strings.Contains(read, "1\tpackage main") {
		t.Fatalf("read output unexpected: %q", read)
	}
	// jail escape refused
	if !strings.HasPrefix(svc.toolRead(ws, toolInput{"path": "../../../etc/passwd"}), "Error:") {
		t.Fatal("path escape must be refused")
	}
}

func TestToolEditExactAndAll(t *testing.T) {
	svc, ws := newTestService(t)
	_ = svc.toolWrite(ws, toolInput{"path": "a.txt", "content": "alpha beta alpha"})
	if out := svc.toolEdit(ws, toolInput{"path": "a.txt", "old_string": "alpha", "new_string": "X"}); !strings.Contains(out, "matches 2 times") {
		t.Fatalf("expected uniqueness error, got: %s", out)
	}
	if out := svc.toolEdit(ws, toolInput{"path": "a.txt", "old_string": "alpha", "new_string": "X", "replace_all": true}); !strings.Contains(out, "2 replacement") {
		t.Fatalf("replace_all failed: %s", out)
	}
	raw, _ := os.ReadFile(filepath.Join(ws, "a.txt"))
	if string(raw) != "X beta X" {
		t.Fatalf("edit result wrong: %q", raw)
	}
	if out := svc.toolEdit(ws, toolInput{"path": "a.txt", "old_string": "nope", "new_string": "y"}); !strings.HasPrefix(out, "Error:") {
		t.Fatalf("missing old_string must error: %s", out)
	}
}

func TestToolGlobAndGrep(t *testing.T) {
	svc, ws := newTestService(t)
	_ = os.MkdirAll(filepath.Join(ws, "node_modules/pkg"), 0o755)
	_ = svc.toolWrite(ws, toolInput{"path": "src/a.kt", "content": "val x = TODO_OF_INTEREST\n"})
	_ = svc.toolWrite(ws, toolInput{"path": "src/b.go", "content": "// TODO_OF_INTEREST here\n"})
	_ = svc.toolWrite(ws, toolInput{"path": "node_modules/pkg/c.js", "content": "TODO_OF_INTEREST\n"})

	globOut := svc.toolGlob(ws, toolInput{"pattern": "src/**/*.kt"})
	if !strings.Contains(globOut, "src/a.kt") || strings.Contains(globOut, "c.js") {
		t.Fatalf("glob wrong: %s", globOut)
	}
	grepOut := svc.toolGrep(ws, toolInput{"pattern": "TODO_OF_INTEREST"})
	if !strings.Contains(grepOut, "src/a.kt:1") || !strings.Contains(grepOut, "src/b.go:1") || strings.Contains(grepOut, "node_modules") {
		t.Fatalf("grep wrong: %s", grepOut)
	}
	if !strings.HasPrefix(svc.toolGrep(ws, toolInput{"pattern": "("}), "Error:") {
		t.Fatal("invalid regex must error")
	}
}

func TestToolTodoWrite(t *testing.T) {
	todos := &todoList{}
	out := toolTodoWrite(toolInput{"todos": []any{
		map[string]any{"content": "step 1", "status": "completed"},
		map[string]any{"content": "step 2", "status": "in_progress"},
	}}, todos)
	if !strings.Contains(out, "[x] step 1") || !strings.Contains(out, "[>] step 2") {
		t.Fatalf("todo render wrong: %s", out)
	}
	if len(todos.items) != 2 {
		t.Fatalf("todos not stored: %v", todos.items)
	}
}

func TestToolBashSystemShell(t *testing.T) {
	svc, ws := newTestService(t)
	out := svc.toolBash(context.Background(), ws, toolInput{"command": "echo harness-ok"})
	if !strings.Contains(out, "harness-ok") {
		t.Fatalf("bash tool failed: %s", out)
	}
}

// ── OpenAI conversion ────────────────────────────────────────────────────────

func TestToOpenAIMessages(t *testing.T) {
	msgs := []CanonicalMessage{
		{Role: "user", Content: []Block{{Type: "text", Text: "hello"}}},
		{Role: "assistant", Content: []Block{
			{Type: "text", Text: "let me look"},
			{Type: "tool_use", ID: "t1", Name: "read", Input: json.RawMessage(`{"path":"a.txt"}`)},
		}},
		{Role: "user", Content: []Block{{Type: "tool_result", ToolUseID: "t1", Content: "file body"}}},
	}
	got := toOpenAIMessages(msgs)
	if len(got) != 3 {
		t.Fatalf("expected 3 openai messages, got %d: %+v", len(got), got)
	}
	if got[0].Role != "user" || *got[0].Content != "hello" {
		t.Fatalf("user msg wrong: %+v", got[0])
	}
	if got[1].Role != "assistant" || len(got[1].ToolCalls) != 1 || got[1].ToolCalls[0].Function.Name != "read" {
		t.Fatalf("assistant msg wrong: %+v", got[1])
	}
	if got[2].Role != "tool" || got[2].ToolCallID != "t1" || *got[2].Content != "file body" {
		t.Fatalf("tool msg wrong: %+v", got[2])
	}
}

// ── full run loop against a fake provider ────────────────────────────────────

// fakeAnthropic serves the Anthropic dialect: turns are scripted.
func fakeAnthropic(t *testing.T, turns []string, status *int) *httptest.Server {
	t.Helper()
	n := 0
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/messages" {
			t.Errorf("unexpected path %s", r.URL.Path)
		}
		if status != nil && *status != 200 {
			w.WriteHeader(*status)
			_, _ = w.Write([]byte(`{"error":{"type":"rate_limit_error","message":"Number of requests too high"}}`))
			return
		}
		if got := r.Header.Get("x-api-key"); got == "" {
			t.Errorf("missing x-api-key")
		}
		var body anthropicStreamRequest
		_ = json.NewDecoder(r.Body).Decode(&body)
		var msg string
		if n < len(turns) {
			msg = turns[n]
		} else {
			msg = turns[len(turns)-1]
		}
		n++
		w.Header().Set("Content-Type", "text/event-stream")
		w.WriteHeader(200)
		switch {
		case strings.HasPrefix(msg, "TOOL:"):
			parts := strings.SplitN(msg[5:], "|", 2)
			tool, input := parts[0], parts[1]
			fmt.Fprintf(w, "event: message_start\ndata: {\"type\":\"message_start\"}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":%q}}\n\n", tool)
			fmt.Fprintf(w, "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":%q}}\n\n", input)
			fmt.Fprintf(w, "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_stop\"}\n\n")
		default:
			fmt.Fprintf(w, "data: {\"type\":\"message_start\"}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\"}}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":%q}}\n\n", msg)
			fmt.Fprintf(w, "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_stop\"}\n\n")
		}
	}))
}

func collectSSE(t *testing.T, rec *httptest.ResponseRecorder) []event {
	t.Helper()
	var out []event
	for _, line := range strings.Split(rec.Body.String(), "\n") {
		line = strings.TrimSpace(line)
		if !strings.HasPrefix(line, "data: ") {
			continue
		}
		var e event
		if err := json.Unmarshal([]byte(line[6:]), &e); err == nil {
			out = append(out, e)
		}
	}
	if len(out) == 0 {
		t.Fatalf("no SSE events decoded; body=%q", rec.Body.String())
	}
	return out
}

func TestHandleRunTextOnly(t *testing.T) {
	svc, _ := newTestService(t)
	server := fakeAnthropic(t, []string{"Hello from the harness"}, nil)
	defer server.Close()

	rec := httptest.NewRecorder()
	req := RunRequest{
		ProviderType: "anthropic",
		BaseURL:      server.URL,
		Model:        "claude-test",
		Keys:         []string{"sk-test"},
		Messages:     []CanonicalMessage{{Role: "user", Content: []Block{{Type: "text", Text: "hi"}}}},
		ToolsEnabled: true,
	}
	body, _ := json.Marshal(req)
	r := httptest.NewRequest("POST", "/api/bridge/harness/run", bytes.NewReader(body))
	svc.HandleRun(rec, r)

	events := collectSSE(t, rec)
	var last event
	for _, e := range events {
		if e.Type == "done" || e.Type == "error" {
			last = e
		}
	}
	if last.Type != "done" {
		t.Fatalf("expected done, got %+v", last)
	}
	if last.Text != "Hello from the harness" {
		t.Fatalf("unexpected final text: %q", last.Text)
	}
}

func TestHandleRunToolLoopAndRotation(t *testing.T) {
	svc, ws := newTestService(t)
	status := 429 // first request of every key is rate-limited once
	turns := []string{
		`TOOL:write|{"path":"notes.txt","content":"written by harness"} `,
		"TASK COMPLETE",
	}
	// Script: request1 (key1) -> 429 -> rotate key2 -> tool_use turn; request2 (key2) -> 429 -> rotate key3 -> final text.
	var seenKeys []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seenKeys = append(seenKeys, r.Header.Get("x-api-key"))
		if status == 429 && len(seenKeys) <= 2 {
			w.WriteHeader(429)
			_, _ = w.Write([]byte(`{"error":{"type":"rate_limit_error","message":"Number of requests too high"}}`))
			return
		}
		idx := 0
		for _, k := range seenKeys {
			if k == "key-c" {
				idx++
			}
		}
		_ = idx
		// After rotation settles (third call onward), serve the script.
		if len(seenKeys) <= 2 {
			return
		}
		scriptIdx := len(seenKeys) - 3 // 0-based over turns
		msg := turns[len(turns)-1]
		if scriptIdx < len(turns) {
			msg = turns[scriptIdx]
		}
		w.Header().Set("Content-Type", "text/event-stream")
		if strings.HasPrefix(msg, "TOOL:") {
			parts := strings.SplitN(msg[5:], "|", 2)
			fmt.Fprintf(w, "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_%d\",\"name\":%q}}\n\n", scriptIdx+1, parts[0])
			fmt.Fprintf(w, "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":%q}}\n\n", parts[1])
			fmt.Fprintf(w, "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_stop\"}\n\n")
		} else {
			fmt.Fprintf(w, "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\"}}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":%q}}\n\n", msg)
			fmt.Fprintf(w, "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n")
			fmt.Fprintf(w, "data: {\"type\":\"message_stop\"}\n\n")
		}
	}))
	defer server.Close()

	rec := httptest.NewRecorder()
	req := RunRequest{
		ProviderType: "anthropic",
		BaseURL:      server.URL,
		Model:        "claude-test",
		Keys:         []string{"key-a", "key-b", "key-c"},
		Messages:     []CanonicalMessage{{Role: "user", Content: []Block{{Type: "text", Text: "write notes then finish"}}}},
		ToolsEnabled: true,
		Workspace:    ws,
	}
	body, _ := json.Marshal(req)
	r := httptest.NewRequest("POST", "/api/bridge/harness/run", bytes.NewReader(body))
	svc.HandleRun(rec, r)

	events := collectSSE(t, rec)
	var rotated bool
	var toolWritten bool
	var done *event
	for i := range events {
		e := events[i]
		if e.Type == "key_rotation" {
			rotated = true
			if e.Reason != "rate_limit" {
				t.Errorf("rotation reason = %q, want rate_limit", e.Reason)
			}
		}
		if e.Type == "tool_call" && e.Name == "write" {
			toolWritten = true
		}
		if e.Type == "done" {
			done = &events[i]
		}
	}
	if !rotated {
		t.Fatal("expected a key_rotation event (429 handling)")
	}
	if !toolWritten {
		t.Fatal("expected the write tool to be invoked")
	}
	if done == nil || !strings.Contains(done.Text, "TASK COMPLETE") {
		t.Fatalf("run did not finish cleanly: %+v", done)
	}
	raw, err := os.ReadFile(filepath.Join(ws, "notes.txt"))
	if err != nil || !strings.Contains(string(raw), "written by harness") {
		t.Fatalf("tool write did not land in workspace: %v %q", err, raw)
	}
}

func TestHandleRunAllKeysRateLimited(t *testing.T) {
	svc, _ := newTestService(t)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(429)
		_, _ = w.Write([]byte(`{"error":{"type":"rate_limit_error"}}`))
	}))
	defer server.Close()

	rec := httptest.NewRecorder()
	req := RunRequest{
		ProviderType: "anthropic",
		BaseURL:      server.URL,
		Model:        "claude-test",
		Keys:         []string{"k1", "k2"},
		Messages:     []CanonicalMessage{{Role: "user", Content: []Block{{Type: "text", Text: "hi"}}}},
	}
	body, _ := json.Marshal(req)
	r := httptest.NewRequest("POST", "/api/bridge/harness/run", bytes.NewReader(body))
	svc.HandleRun(rec, r)

	events := collectSSE(t, rec)
	last := events[len(events)-1]
	if last.Type != "error" || !strings.Contains(last.Message, "All 2 API keys hit rate limits") {
		t.Fatalf("expected honest exhaustion error, got %+v", last)
	}
}

func TestHandleModelsRotation(t *testing.T) {
	svc, _ := newTestService(t)
	var calls int
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		if r.URL.Path != "/v1/models" {
			t.Errorf("anthropic models path wrong: %s", r.URL.Path)
		}
		if calls == 1 {
			w.WriteHeader(429)
			return
		}
		_, _ = w.Write([]byte(`{"data":[{"id":"claude-a"},{"id":"claude-b"},{"id":"claude-a"}]}`))
	}))
	defer server.Close()

	rec := httptest.NewRecorder()
	body, _ := json.Marshal(ModelsRequest{ProviderType: "anthropic", BaseURL: server.URL, Keys: []string{"k1", "k2"}})
	r := httptest.NewRequest("POST", "/api/bridge/harness/models", bytes.NewReader(body))
	svc.HandleModels(rec, r)

	if rec.Code != 200 {
		t.Fatalf("models handler failed: %d %s", rec.Code, rec.Body.String())
	}
	var resp struct {
		Models []string `json:"models"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &resp)
	if len(resp.Models) != 2 || resp.Models[0] != "claude-a" || resp.Models[1] != "claude-b" {
		t.Fatalf("model list wrong: %+v", resp.Models)
	}
	if calls != 2 {
		t.Fatalf("expected key rotation to retry listing, calls=%d", calls)
	}
}

func TestOpenAIStreamToolCalls(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/chat/completions" {
			t.Errorf("openai path wrong: %s", r.URL.Path)
		}
		w.Header().Set("Content-Type", "text/event-stream")
		fmt.Fprintf(w, "data: {\"choices\":[{\"delta\":{\"content\":\"Working on it\"}}]}\n\n")
		fmt.Fprintf(w, "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"bash\",\"arguments\":\"{\\\"command\\\":\"}}]}}]}\n\n")
		fmt.Fprintf(w, "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"ls\\\"}\"}}]}}]}\n\n")
		fmt.Fprintf(w, "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n")
		fmt.Fprintf(w, "data: [DONE]\n\n")
	}))
	defer server.Close()

	reply, err := callOpenAIStream(context.Background(), server.URL, "k", "m", "sys",
		[]CanonicalMessage{{Role: "user", Content: []Block{{Type: "text", Text: "run ls"}}}},
		toolDefinitions(), nil)
	if err != nil {
		t.Fatalf("openai stream failed: %v", err)
	}
	if reply.replyText() != "Working on it" {
		t.Fatalf("text wrong: %q", reply.replyText())
	}
	if len(reply.ToolUses) != 1 || reply.ToolUses[0].Name != "bash" {
		t.Fatalf("tool use wrong: %+v", reply.ToolUses)
	}
	if string(reply.ToolUses[0].Input) != `{"command":"ls"}` {
		t.Fatalf("accumulated args wrong: %s", reply.ToolUses[0].Input)
	}
}
