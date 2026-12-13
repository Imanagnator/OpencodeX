// Package harness implements the OpencodeX BYOAK agent harness: a Claude
// Code-style agentic tool loop (system prompt + native tools + multi-turn
// tool execution) that runs entirely on-device behind the Go bridge, driven
// by the user's own provider API keys.
//
// Wire surface (all Bearer-authenticated loopback endpoints):
//
//	POST /api/bridge/harness/run    -> SSE event stream of one agent run
//	POST /api/bridge/harness/models -> dynamic model listing for a provider
//
// The conversation format exchanged with the app is the Anthropic Messages
// canonical form (role + content blocks incl. tool_use / tool_result). The
// harness converts it to the OpenAI chat-completions shape when the profile
// speaks that dialect, runs the tool loop until the model stops or the turn
// budget is exhausted, and streams every step back as typed SSE events.
package harness

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"

	"opencodex-bridge/pkg/cloudws"
	"opencodex-bridge/pkg/swarm"
	"opencodex-bridge/pkg/workspace"
)

const (
	// MaxRunBodyBytes caps the run request body (a full conversation with
	// tool results; 8 MiB is far above anything a mobile chat can produce).
	MaxRunBodyBytes = 8 << 20
	// DefaultMaxTurns bounds one run's model<->tool round-trips.
	DefaultMaxTurns = 25
	// HardMaxTurns is the absolute ceiling the app can request.
	HardMaxTurns = 50
	// MaxKeysPerRun matches the app-side 12-key cap with headroom.
	MaxKeysPerRun = 12
)

// Service hosts the harness endpoints. The workspace service supplies the
// on-device jail (home/workspace directories, prefix shell environment) that
// the native tools operate inside — identical jail to the Files/Git panels.
type Service struct {
	Workspace *workspace.Service
	Control   *workspace.ControlHub
	Swarm     *swarm.Engine
	Cloud     *cloudws.Manager
}

// Block is one content block of the canonical (Anthropic-shaped) conversation.
type Block struct {
	Type      string          `json:"type"` // text | tool_use | tool_result
	Text      string          `json:"text,omitempty"`
	ID        string          `json:"id,omitempty"`          // tool_use id
	Name      string          `json:"name,omitempty"`        // tool name
	Input     json.RawMessage `json:"input,omitempty"`       // tool_use input object
	ToolUseID string          `json:"tool_use_id,omitempty"` // tool_result back-reference
	Content   string          `json:"content,omitempty"`     // tool_result output
	IsError   bool            `json:"is_error,omitempty"`
}

// CanonicalMessage is one conversation entry in the canonical wire format.
type CanonicalMessage struct {
	Role    string  `json:"role"` // "user" | "assistant"
	Content []Block `json:"content"`
}

// RunRequest is the payload of POST /api/bridge/harness/run.
type RunRequest struct {
	ProviderType string             `json:"providerType"` // "anthropic" | "openai"
	BaseURL      string             `json:"baseUrl"`
	Model        string             `json:"model"`
	System       string             `json:"system,omitempty"` // profile override; default prompt when empty
	Keys         []string           `json:"keys"`             // rotation pool, first = primary
	Messages     []CanonicalMessage `json:"messages"`         // prior thread, last entry = the new user message
	MaxTurns     int                `json:"maxTurns,omitempty"`
	MaxTokens    int                `json:"maxTokens,omitempty"`
	Workspace    string             `json:"workspace,omitempty"` // active workspace dir (tool jail root)
	ToolsEnabled bool               `json:"toolsEnabled"`
}

// ModelsRequest is the payload of POST /api/bridge/harness/models.
type ModelsRequest struct {
	ProviderType string   `json:"providerType"`
	BaseURL      string   `json:"baseUrl"`
	Keys         []string `json:"keys"`
}

// event is one SSE frame streamed back to the app during a run.
type event struct {
	Type      string `json:"type"`
	Text      string `json:"text,omitempty"` // text delta / notice / done payload
	Turn      int    `json:"turn,omitempty"` // current turn (1-based)
	MaxTurns  int    `json:"maxTurns,omitempty"`
	ID        string `json:"id,omitempty"`      // tool id
	Name      string `json:"name,omitempty"`    // tool name
	Input     any    `json:"input,omitempty"`   // tool input object (as parsed)
	Output    string `json:"output,omitempty"`  // tool result (truncated)
	IsError   bool   `json:"isError,omitempty"` // tool result errored
	DeltaMs   int64  `json:"durationMs,omitempty"`
	FromKey   int    `json:"fromKey,omitempty"` // key rotation: 1-based index used before
	ToKey     int    `json:"toKey,omitempty"`   // key rotation: 1-based index used next
	Reason    string `json:"reason,omitempty"`  // key rotation reason: rate_limit | auth
	Detail    string                  `json:"detail,omitempty"`  // short HTTP/body detail for diagnostics
	ToolCalls int                     `json:"toolCalls,omitempty"`
	Message   string                  `json:"message,omitempty"` // error payload
	Control   *workspace.ControlEvent `json:"control,omitempty"` // app_control payload (close_app / schedule_clock)
}

// writeSSE frames one event and flushes it immediately.
func writeSSE(w http.ResponseWriter, e event) {
	buf := &bytes.Buffer{}
	if err := json.NewEncoder(buf).Encode(e); err != nil {
		return
	}
	fmt.Fprintf(w, "data: %s\n\n", strings.TrimRight(buf.String(), "\n"))
	if f, ok := w.(http.Flusher); ok {
		f.Flush()
	}
}

// HandleModels lists the provider's model IDs, rotating through the key pool
// until one key succeeds (429/auth fallbacks only — no blind retries).
func (s *Service) HandleModels(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONError(w, http.StatusMethodNotAllowed, "POST required")
		return
	}
	var req ModelsRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&req); err != nil {
		writeJSONError(w, http.StatusBadRequest, "invalid json")
		return
	}
	base := strings.TrimRight(strings.TrimSpace(req.BaseURL), "/")
	if base == "" || req.ProviderType == "" {
		writeJSONError(w, http.StatusBadRequest, "providerType and baseUrl are required")
		return
	}
	keys := sanitizeKeys(req.Keys)
	if len(keys) == 0 {
		writeJSONError(w, http.StatusBadRequest, "no API keys configured for this profile")
		return
	}

	ring := newKeyRing(keys)
	var lastErr string
	for attempt := 0; attempt < len(keys); attempt++ {
		key := ring.current()
		ids, err := listModels(r.Context(), req.ProviderType, base, key)
		if err == nil {
			writeJSONOK(w, map[string]any{"models": ids, "keyIndex": ring.index() + 1})
			return
		}
		lastErr = err.Error()
		class := classifyFailure(err)
		if class != failRateLimit && class != failAuth {
			break // permanent failure — retrying other keys cannot help
		}
		if !ring.rotate() {
			break
		}
	}
	writeJSONError(w, http.StatusBadGateway, "model listing failed: "+lastErr)
}

// sanitizeKeys trims, de-duplicates and caps the caller-supplied key pool.
func sanitizeKeys(raw []string) []string {
	out := make([]string, 0, len(raw))
	seen := map[string]bool{}
	for _, k := range raw {
		k = strings.TrimSpace(k)
		if k == "" || seen[k] {
			continue
		}
		seen[k] = true
		out = append(out, k)
		if len(out) >= MaxKeysPerRun {
			break
		}
	}
	return out
}

func writeJSONError(w http.ResponseWriter, code int, msg string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": msg})
}

func writeJSONOK(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(v)
}
