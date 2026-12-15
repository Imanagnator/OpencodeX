package cloudws

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
)

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func (m *Manager) HandleStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"github": st, "cloud": st})
}

func (m *Manager) HandleConnect(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req ConnectRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 32*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	st, err := m.Connect(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error(), "github": st, "cloud": st})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "github": st, "cloud": st})
}

func (m *Manager) HandleRepos(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	repos, err := m.ListRepos(r.Context())
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error(), "github": m.Status()})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "repos": repos, "github": st, "cloud": st})
}

func (m *Manager) HandleLock(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req LockRepoRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	st, err := m.LockRepo(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error(), "github": st, "cloud": st})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "github": st, "cloud": st})
}

func (m *Manager) HandleUnlock(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	st := m.UnlockRepo()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "github": st, "cloud": st})
}

func (m *Manager) HandleMode(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req ModeRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	st, err := m.SetExecutionMode(req.ExecutionMode)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error(), "github": st, "cloud": st})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "github": st, "cloud": st})
}

func (m *Manager) HandleCooldown(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req CooldownRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	st := m.SetPushCooldown(req.PushCooldownSeconds)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "github": st, "cloud": st})
}

func (m *Manager) HandleRateLimit(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	rl, err := m.RefreshRateLimit(r.Context())
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error(), "github": m.Status()})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "rateLimit": rl, "github": st, "cloud": st})
}

func (m *Manager) HandlePush(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req PushRequest
	if r.Body != nil {
		_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 32*1024)).Decode(&req)
	}
	res, err := m.PushWorkspace(r.Context(), req)
	if err != nil {
		var cdErr *CooldownError
		if errors.As(err, &cdErr) {
			w.Header().Set("Retry-After", strconv.Itoa(cdErr.RemainingSeconds))
			st := m.Status()
			writeJSON(w, http.StatusTooManyRequests, map[string]any{
				"error":                cdErr.Error(),
				"cooldownRemainingSec": cdErr.RemainingSeconds,
				"nextPushAllowedAtMs":  cdErr.NextAllowedAtMs,
				"github":               st,
				"cloud":                st,
			})
			return
		}
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "result": res, "github": st, "cloud": st})
}

func (m *Manager) HandleDispatch(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req DispatchRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 32*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	msg, err := m.DispatchWorkflow(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "message": msg, "github": st, "cloud": st})
}

func (m *Manager) HandleRuns(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	limit := 8
	if raw := r.URL.Query().Get("limit"); raw != "" {
		if n, err := strconv.Atoi(raw); err == nil && n > 0 {
			limit = n
		}
	}
	runs, err := m.ListRuns(r.Context(), limit)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "runs": runs, "github": st, "cloud": st})
}

func (m *Manager) HandlePull(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req PullRequest
	if r.Body != nil {
		_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 32*1024)).Decode(&req)
	}
	res, err := m.PullAndDownloadBuild(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	st := m.Status()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "result": res, "github": st, "cloud": st})
}

func (m *Manager) HandleDisconnect(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	st := m.Disconnect()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "github": st, "cloud": st})
}
