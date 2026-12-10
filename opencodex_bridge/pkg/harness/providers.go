package harness

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// This file speaks the two provider dialects the BYOAK harness supports:
//
//  - anthropic: POST {base}/v1/messages, x-api-key auth, Anthropic SSE
//  - openai:    POST {base}/chat/completions, Bearer auth, OpenAI SSE
//
// Both are decoded into the same normalized reply so the agent loop is
// dialect-agnostic. All streaming: text and tool calls surface as they
// arrive, never buffered to the end.
//
// DNS note: the bridge binary already overrides net.DefaultResolver for
// Android (pkg/androiddns init), so the default transport dials correctly
// without any custom dialer here.

var harnessHTTPClient = &http.Client{
	Transport: &http.Transport{
		Proxy:                 nil, // provider APIs are hit directly, not via the local engine
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          4,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   15 * time.Second,
		ResponseHeaderTimeout: 120 * time.Second,
	},
}

// providerBlock accumulates one streaming content block until it completes.
type providerBlock struct {
	kind     string // "text" | "tool_use"
	text     string
	toolID   string
	toolName string
	json     string // accumulating tool_use input JSON
}

// providerReply is the normalized model reply for one API call.
type providerReply struct {
	TextParts  []string
	ToolUses   []providerToolUse
	StopReason string
}

type providerToolUse struct {
	ID    string
	Name  string
	Input json.RawMessage
}

// modelReplyText joins the text parts of a reply.
func (r *providerReply) replyText() string {
	return strings.TrimSpace(strings.Join(r.TextParts, ""))
}

// callModel performs one streaming model call with key rotation. On a
// rate-limit or auth failure with more keys available it rotates and retries
// the SAME call (never a duplicate send of a completed stream — rotation only
// happens when the API rejected the request before any content arrived).
func (h *loopRunner) callModel(ctx context.Context, msgs []CanonicalMessage, tools []toolSpec) (*providerReply, error) {
	for {
		key := h.keys.current()
		reply, err := h.callModelOnce(ctx, key, msgs, tools)
		if err == nil {
			return reply, nil
		}
		class := classifyFailure(err)
		if (class != failRateLimit && class != failAuth) || !h.keys.hasMore() {
			return nil, err
		}
		from := h.keys.index() + 1
		to := from + 1
		if h.keys.rotate() {
			h.emit(event{Type: "key_rotation", FromKey: from, ToKey: to, Reason: string(class), Detail: truncateDetail(err.Error())})
			continue
		}
		return nil, err
	}
}

// callModelOnce dispatches to the dialect-specific streaming client.
func (h *loopRunner) callModelOnce(ctx context.Context, key string, msgs []CanonicalMessage, tools []toolSpec) (*providerReply, error) {
	switch strings.ToLower(h.req.ProviderType) {
	case "anthropic":
		return callAnthropicStream(ctx, h.req.BaseURL, key, h.req.Model, h.req.System, h.req.MaxTokens, msgs, tools, h.onTextDelta)
	default:
		return callOpenAIStream(ctx, h.req.BaseURL, key, h.req.Model, h.req.System, msgs, tools, h.onTextDelta)
	}
}

// ── Anthropic dialect ────────────────────────────────────────────────────────

type anthropicStreamRequest struct {
	Model     string             `json:"model"`
	MaxTokens int                `json:"max_tokens"`
	System    string             `json:"system,omitempty"`
	Messages  []CanonicalMessage `json:"messages"`
	Tools     []anthropicTool    `json:"tools,omitempty"`
	Stream    bool               `json:"stream"`
}

type anthropicTool struct {
	Name        string         `json:"name"`
	Description string         `json:"description"`
	InputSchema map[string]any `json:"input_schema"`
}

func callAnthropicStream(
	ctx context.Context,
	baseURL, apiKey, model, system string,
	maxTokens int,
	msgs []CanonicalMessage,
	tools []toolSpec,
	onTextDelta func(string),
) (*providerReply, error) {
	if maxTokens <= 0 {
		maxTokens = 8192
	}
	body := anthropicStreamRequest{
		Model:     model,
		MaxTokens: maxTokens,
		System:    system,
		Messages:  msgs,
		Stream:    true,
	}
	if len(tools) > 0 {
		body.Tools = make([]anthropicTool, 0, len(tools))
		for _, t := range tools {
			body.Tools = append(body.Tools, anthropicTool{Name: t.Name, Description: t.Description, InputSchema: t.Schema})
		}
	}
	payload, err := json.Marshal(body)
	if err != nil {
		return nil, err
	}
	url := strings.TrimRight(baseURL, "/") + "/v1/messages"
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(payload))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "text/event-stream")
	req.Header.Set("x-api-key", apiKey)
	req.Header.Set("anthropic-version", "2023-06-01")

	resp, err := harnessHTTPClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, requestError(resp.StatusCode, readBodySnippet(resp.Body))
	}

	reply := &providerReply{}
	blocks := map[int]*providerBlock{} // index -> accumulating block
	type blockOrder struct {
		index int
	}
	var order []int

	sc := bufio.NewScanner(resp.Body)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" || strings.HasPrefix(line, ":") || !strings.HasPrefix(line, "data:") {
			continue
		}
		payload := strings.TrimSpace(strings.TrimPrefix(line, "data:"))
		if payload == "" || payload == "[DONE]" {
			continue
		}
		var frame struct {
			Type string `json:"type"`
			// content_block_start
			Index        int `json:"index"`
			ContentBlock struct {
				Type string `json:"type"`
				ID   string `json:"id"`
				Name string `json:"name"`
				Text string `json:"text"`
			} `json:"content_block"`
			// content_block_delta | message_delta (parsed per event type)
			Delta json.RawMessage `json:"delta"`
			Error struct {
				Type    string `json:"type"`
				Message string `json:"message"`
			} `json:"error"`
		}
		if err := json.Unmarshal([]byte(payload), &frame); err != nil {
			continue
		}
		switch frame.Type {
		case "error":
			return nil, requestError(http.StatusInternalServerError, frame.Error.Message)
		case "content_block_start":
			blk := &providerBlock{kind: frame.ContentBlock.Type}
			switch frame.ContentBlock.Type {
			case "text":
				blk.text = frame.ContentBlock.Text
			case "tool_use":
				blk.toolID = frame.ContentBlock.ID
				blk.toolName = frame.ContentBlock.Name
			}
			blocks[frame.Index] = blk
			order = append(order, frame.Index)
		case "content_block_delta":
			blk := blocks[frame.Index]
			if blk == nil {
				continue
			}
			var delta struct {
				Type        string `json:"type"`
				Text        string `json:"text"`
				PartialJSON string `json:"partial_json"`
			}
			if json.Unmarshal(frame.Delta, &delta) != nil {
				continue
			}
			switch delta.Type {
			case "text_delta":
				if delta.Text != "" {
					blk.text += delta.Text
					if onTextDelta != nil {
						onTextDelta(delta.Text)
					}
				}
			case "input_json_delta":
				blk.json += delta.PartialJSON
			}
		case "content_block_stop":
			// nothing — accumulated content is final
		case "message_delta":
			var delta struct {
				StopReason string `json:"stop_reason"`
			}
			if json.Unmarshal(frame.Delta, &delta) == nil && delta.StopReason != "" {
				reply.StopReason = delta.StopReason
			}
		case "message_stop":
			goto done
		}
	}
done:
	if err := sc.Err(); err != nil {
		return nil, err
	}

	for _, idx := range order {
		blk := blocks[idx]
		if blk == nil {
			continue
		}
		switch blk.kind {
		case "text":
			if strings.TrimSpace(blk.text) != "" {
				reply.TextParts = append(reply.TextParts, blk.text)
			}
		case "tool_use":
			input := json.RawMessage(blk.json)
			if len(input) == 0 || !json.Valid(input) {
				input = json.RawMessage(`{}`)
			}
			reply.ToolUses = append(reply.ToolUses, providerToolUse{ID: blk.toolID, Name: blk.toolName, Input: input})
		}
	}
	if reply.StopReason == "" {
		reply.StopReason = "end_turn"
	}
	return reply, nil
}

// ── OpenAI dialect ───────────────────────────────────────────────────────────

type openaiStreamRequest struct {
	Model      string          `json:"model"`
	Messages   []openaiMessage `json:"messages"`
	Tools      []openaiTool    `json:"tools,omitempty"`
	ToolChoice string          `json:"tool_choice,omitempty"`
	Stream     bool            `json:"stream"`
}

type openaiMessage struct {
	Role       string           `json:"role"`
	Content    *string          `json:"content,omitempty"`
	ToolCalls  []openaiToolCall `json:"tool_calls,omitempty"`
	ToolCallID string           `json:"tool_call_id,omitempty"`
}

type openaiToolCall struct {
	// Index is used inside streaming deltas; ID/Function in finished messages.
	Index    int          `json:"index,omitempty"`
	ID       string       `json:"id,omitempty"`
	Type     string       `json:"type,omitempty"`
	Function openaiFnCall `json:"function,omitempty"`
}

type openaiFnCall struct {
	Name      string `json:"name,omitempty"`
	Arguments string `json:"arguments,omitempty"`
}

type openaiTool struct {
	Type     string         `json:"type"`
	Function openaiToolSpec `json:"function"`
}

type openaiToolSpec struct {
	Name        string         `json:"name"`
	Description string         `json:"description"`
	Parameters  map[string]any `json:"parameters"`
}

func toOpenAIMessages(msgs []CanonicalMessage) []openaiMessage {
	out := make([]openaiMessage, 0, len(msgs))
	for _, m := range msgs {
		switch m.Role {
		case "user":
			var texts []string
			var results []Block
			for _, b := range m.Content {
				if b.Type == "text" && strings.TrimSpace(b.Text) != "" {
					texts = append(texts, b.Text)
				} else if b.Type == "tool_result" {
					results = append(results, b)
				}
			}
			// Tool results become dedicated "tool" messages (OpenAI shape).
			for _, r := range results {
				content := r.Content
				if content == "" {
					content = "(empty tool output)"
				}
				out = append(out, openaiMessage{Role: "tool", ToolCallID: r.ToolUseID, Content: &content})
			}
			if len(texts) > 0 {
				joined := strings.Join(texts, "\n\n")
				out = append(out, openaiMessage{Role: "user", Content: &joined})
			}
		case "assistant":
			var texts []string
			var calls []openaiToolCall
			for _, b := range m.Content {
				switch b.Type {
				case "text":
					if strings.TrimSpace(b.Text) != "" {
						texts = append(texts, b.Text)
					}
				case "tool_use":
					calls = append(calls, openaiToolCall{
						ID:   b.ID,
						Type: "function",
						Function: openaiFnCall{
							Name:      b.Name,
							Arguments: string(b.Input),
						},
					})
				}
			}
			msg := openaiMessage{Role: "assistant"}
			if len(texts) > 0 {
				joined := strings.Join(texts, "\n\n")
				msg.Content = &joined
			}
			if len(calls) > 0 {
				msg.ToolCalls = calls
			}
			out = append(out, msg)
		}
	}
	return out
}

func callOpenAIStream(
	ctx context.Context,
	baseURL, apiKey, model, system string,
	msgs []CanonicalMessage,
	tools []toolSpec,
	onTextDelta func(string),
) (*providerReply, error) {
	wire := make([]openaiMessage, 0, len(msgs)+1)
	if strings.TrimSpace(system) != "" {
		sys := system
		wire = append(wire, openaiMessage{Role: "system", Content: &sys})
	}
	wire = append(wire, toOpenAIMessages(msgs)...)

	body := openaiStreamRequest{Model: model, Messages: wire, Stream: true}
	if len(tools) > 0 {
		body.Tools = make([]openaiTool, 0, len(tools))
		for _, t := range tools {
			body.Tools = append(body.Tools, openaiTool{
				Type:     "function",
				Function: openaiToolSpec{Name: t.Name, Description: t.Description, Parameters: t.Schema},
			})
		}
		body.ToolChoice = "auto"
	}
	payload, err := json.Marshal(body)
	if err != nil {
		return nil, err
	}
	url := strings.TrimRight(baseURL, "/") + "/chat/completions"
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(payload))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "text/event-stream")
	if apiKey != "" {
		req.Header.Set("Authorization", "Bearer "+apiKey)
	}

	resp, err := harnessHTTPClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, requestError(resp.StatusCode, readBodySnippet(resp.Body))
	}

	reply := &providerReply{}
	textOrder := []openaiToolCall{}
	argBuf := map[int]*strings.Builder{}

	sc := bufio.NewScanner(resp.Body)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" || strings.HasPrefix(line, ":") || !strings.HasPrefix(line, "data:") {
			continue
		}
		payload := strings.TrimSpace(strings.TrimPrefix(line, "data:"))
		if payload == "[DONE]" {
			break
		}
		var frame struct {
			Choices []struct {
				Delta struct {
					Content   string `json:"content"`
					ToolCalls []struct {
						Index    int    `json:"index"`
						ID       string `json:"id"`
						Function struct {
							Name      string `json:"name"`
							Arguments string `json:"arguments"`
						} `json:"function"`
					} `json:"tool_calls"`
				} `json:"delta"`
				FinishReason *string `json:"finish_reason"`
			} `json:"choices"`
			Error *struct {
				Message string `json:"message"`
			} `json:"error"`
		}
		if err := json.Unmarshal([]byte(payload), &frame); err != nil {
			continue
		}
		if frame.Error != nil && frame.Error.Message != "" {
			return nil, requestError(http.StatusInternalServerError, frame.Error.Message)
		}
		for _, choice := range frame.Choices {
			if choice.Delta.Content != "" {
				reply.TextParts = append(reply.TextParts, choice.Delta.Content)
				if onTextDelta != nil {
					onTextDelta(choice.Delta.Content)
				}
			}
			for _, tc := range choice.Delta.ToolCalls {
				cur, exists := argBuf[tc.Index]
				if !exists {
					cur = &strings.Builder{}
					argBuf[tc.Index] = cur
					textOrder = append(textOrder, openaiToolCall{Index: tc.Index, ID: tc.ID, Function: openaiFnCall{Name: tc.Function.Name}})
				}
				if tc.ID != "" {
					textOrder[len(textOrder)-1].ID = tc.ID
				}
				if tc.Function.Name != "" {
					textOrder[len(textOrder)-1].Function.Name = tc.Function.Name
				}
				if tc.Function.Arguments != "" {
					cur.WriteString(tc.Function.Arguments)
				}
			}
			if choice.FinishReason != nil {
				reply.StopReason = *choice.FinishReason
			}
		}
	}
	if err := sc.Err(); err != nil {
		return nil, err
	}

	for _, tc := range textOrder {
		args := "{}"
		if buf := argBuf[tc.Index]; buf != nil && buf.Len() > 0 {
			args = buf.String()
		}
		if !json.Valid([]byte(args)) {
			args = "{}"
		}
		reply.ToolUses = append(reply.ToolUses, providerToolUse{ID: tc.ID, Name: tc.Function.Name, Input: json.RawMessage(args)})
	}
	if reply.ToolUses != nil && reply.StopReason == "" {
		reply.StopReason = "tool_calls"
	}
	if reply.StopReason == "" {
		reply.StopReason = "stop"
	}
	// OpenAI tool ids are optional for some gateways — synthesize stable ones
	// when absent so tool_result back-references always resolve.
	for i := range reply.ToolUses {
		if reply.ToolUses[i].ID == "" {
			reply.ToolUses[i].ID = fmt.Sprintf("call_%d_%d", time.Now().UnixMilli(), i)
		}
	}
	return reply, nil
}

// ── model listing ────────────────────────────────────────────────────────────

// listModels fetches the provider's model catalog.
//   - anthropic: GET {base}/v1/models (x-api-key + anthropic-version)
//   - openai:    GET {base}/models (Bearer)
func listModels(ctx context.Context, providerType, baseURL, apiKey string) ([]string, error) {
	var url, authHeader, authValue string
	if strings.EqualFold(providerType, "anthropic") {
		url = strings.TrimRight(baseURL, "/") + "/v1/models"
		authHeader = "x-api-key"
		authValue = apiKey
	} else {
		url = strings.TrimRight(baseURL, "/") + "/models"
		authHeader = "Authorization"
		authValue = "Bearer " + apiKey
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set(authHeader, authValue)
	if strings.EqualFold(providerType, "anthropic") {
		req.Header.Set("anthropic-version", "2023-06-01")
	}
	resp, err := harnessHTTPClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, requestError(resp.StatusCode, readBodySnippet(resp.Body))
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	var root struct {
		Data []struct {
			ID   string `json:"id"`
			Name string `json:"name"`
		} `json:"data"`
		Models []struct {
			ID   string `json:"id"`
			Name string `json:"name"`
		} `json:"models"`
	}
	if err := json.Unmarshal(raw, &root); err != nil {
		return nil, fmt.Errorf("endpoint returned no parseable model list")
	}
	entries := root.Data
	if len(entries) == 0 {
		entries = root.Models
	}
	ids := make([]string, 0, len(entries))
	for _, m := range entries {
		id := strings.TrimSpace(m.ID)
		if id == "" {
			id = strings.TrimSpace(m.Name)
		}
		if id != "" {
			ids = append(ids, id)
		}
	}
	if len(ids) == 0 {
		return nil, fmt.Errorf("endpoint returned an empty model list")
	}
	// de-duplicate + sort for a stable picker
	seen := map[string]bool{}
	uniq := ids[:0]
	for _, id := range ids {
		if !seen[id] {
			seen[id] = true
			uniq = append(uniq, id)
		}
	}
	for i := 1; i < len(uniq); i++ {
		for j := i; j > 0 && uniq[j] < uniq[j-1]; j-- {
			uniq[j], uniq[j-1] = uniq[j-1], uniq[j]
		}
	}
	return uniq, nil
}

// ── failure classification & helpers ─────────────────────────────────────────

type failureClass string

const (
	failRateLimit failureClass = "rate_limit"
	failAuth      failureClass = "auth"
	failPermanent failureClass = "permanent"
)

// apiError carries the HTTP status so failures can be classified.
type apiError struct {
	status int
	body   string
}

func (e *apiError) Error() string {
	if e.body != "" {
		return fmt.Sprintf("HTTP %d: %s", e.status, e.body)
	}
	return fmt.Sprintf("HTTP %d", e.status)
}

func requestError(status int, body string) error {
	return &apiError{status: status, body: body}
}

// classifyFailure maps an error onto rate_limit / auth / permanent. Rate
// limits and auth failures justify rotating to the next pool key; everything
// else is surfaced honestly without retries (token-bleed rule).
func classifyFailure(err error) failureClass {
	if err == nil {
		return failPermanent
	}
	apiErr, ok := err.(*apiError)
	if !ok {
		msg := strings.ToLower(err.Error())
		if strings.Contains(msg, "rate limit") || strings.Contains(msg, "too many requests") || strings.Contains(msg, "quota") {
			return failRateLimit
		}
		if strings.Contains(msg, "invalid api key") || strings.Contains(msg, "unauthorized") || strings.Contains(msg, "authentication") {
			return failAuth
		}
		return failPermanent
	}
	body := strings.ToLower(apiErr.body)
	switch {
	case apiErr.status == http.StatusTooManyRequests,
		strings.Contains(body, "rate_limit"),
		strings.Contains(body, "rate limit"),
		strings.Contains(body, "too many requests"),
		strings.Contains(body, "quota exceeded"),
		strings.Contains(body, "billing limit"):
		return failRateLimit
	case apiErr.status == http.StatusUnauthorized, apiErr.status == http.StatusForbidden,
		strings.Contains(body, "invalid api key"),
		strings.Contains(body, "invalid_api_key"),
		strings.Contains(body, "invalid x-api-key"),
		strings.Contains(body, "unauthorized"),
		strings.Contains(body, "authentication_error"),
		strings.Contains(body, "incorrect api key"):
		return failAuth
	default:
		return failPermanent
	}
}

func readBodySnippet(body io.Reader) string {
	raw, err := io.ReadAll(io.LimitReader(body, 16<<10))
	if err != nil {
		return ""
	}
	return truncateDetail(string(raw))
}

func truncateDetail(s string) string {
	s = strings.TrimSpace(strings.Join(strings.Fields(s), " "))
	if len(s) > 220 {
		return s[:220] + "…"
	}
	return s
}
