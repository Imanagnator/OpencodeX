package workspace

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os/exec"
	"strings"
	"sync"
	"time"
)

// ControlEvent is one structured action pushed from an AI agent (either the
// BYOAK harness or OpenCode via `ocodex-ctl`) or from a completed local
// background job to the Android app over `/api/bridge/control/events`.
type ControlEvent struct {
	ID                 string `json:"id"`
	Action             string `json:"action"` // close_app | schedule_clock | cancel_clock | job_completed
	Reason             string `json:"reason,omitempty"`
	Mode               string `json:"mode,omitempty"` // full | minimize | deep_sleep | light_sleep
	Label              string `json:"label,omitempty"`
	Prompt             string `json:"prompt,omitempty"`
	DelayMinutes       int    `json:"delayMinutes,omitempty"`
	JobID              string `json:"jobId,omitempty"`
	ClockID            string `json:"clockId,omitempty"`
	ExitCode           int    `json:"exitCode,omitempty"`
	DurationMs         int64  `json:"durationMs,omitempty"`
	OutputTail         string `json:"outputTail,omitempty"`
	Command            string `json:"command,omitempty"`
	CloseAfterWake     bool   `json:"closeAfterWake,omitempty"`
	SessionTarget      string `json:"sessionTarget,omitempty"` // same_session (default) | new_session
	SessionTitle       string `json:"sessionTitle,omitempty"`  // optional custom title when sessionTarget=new_session
	CreatedAtMs        int64  `json:"createdAtMs"`
}

// BackgroundJob tracks one detached local command started by the AI agent or
// user for Light Sleep ("run in background while user switches apps, wake AI
// immediately when finished").
type BackgroundJob struct {
	ID          string `json:"id"`
	Command     string `json:"command"`
	Dir         string `json:"dir"`
	Status      string `json:"status"` // running | completed | failed | killed | timed_out
	ExitCode    int    `json:"exitCode"`
	StartedAtMs int64  `json:"startedAtMs"`
	EndedAtMs   int64  `json:"endedAtMs,omitempty"`
	DurationMs  int64  `json:"durationMs"`
	OutputTail  string `json:"outputTail"`
	WakePrompt  string `json:"wakePrompt,omitempty"`
	WakeLabel   string `json:"wakeLabel,omitempty"`

	cancel context.CancelFunc `json:"-"`
	buf    *tailBuffer        `json:"-"`
}

// tailBuffer keeps the last `limit` bytes written to it so long-running
// background builds never blow up RAM while still returning the useful tail
// when the job completes.
type tailBuffer struct {
	mu      sync.Mutex
	limit   int
	data    []byte
	dropped int
}

func newTailBuffer(limit int) *tailBuffer {
	if limit <= 0 {
		limit = 16 << 10
	}
	return &tailBuffer{limit: limit}
}

func (b *tailBuffer) Write(p []byte) (int, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if len(p) >= b.limit {
		b.dropped += len(b.data) + (len(p) - b.limit)
		b.data = append(b.data[:0], p[len(p)-b.limit:]...)
		return len(p), nil
	}
	b.data = append(b.data, p...)
	if len(b.data) > b.limit {
		excess := len(b.data) - b.limit
		b.dropped += excess
		b.data = append(b.data[:0], b.data[excess:]...)
	}
	return len(p), nil
}

func (b *tailBuffer) String() string {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.dropped > 0 {
		return fmt.Sprintf("…[earlier %d bytes omitted]\n%s", b.dropped, string(b.data))
	}
	return string(b.data)
}

const (
	maxBackgroundJobs       = 8
	maxJobHistory           = 32
	defaultJobMaxDuration   = 60 * time.Minute
	maxControlPendingEvents = 64
	jobTailBufferBytes      = 16 << 10
)

// ControlHub coordinates AI-initiated app-control requests (close app,
// schedule Agent Clock) and local background jobs with completion wakeups.
type ControlHub struct {
	ws *Service

	// OnJobFinished, when set (e.g. by Agent Swarm), is called whenever a
	// background job completes BEFORE `job_completed` is broadcast. Returning
	// true indicates the Swarm has taken over recovery for a failed job and
	// suppresses premature AI wakeup until recovery finishes or hits a dead end.
	OnJobFinished func(job BackgroundJob) (suppressWake bool)

	mu          sync.Mutex
	subscribers map[chan ControlEvent]struct{}
	pending     []ControlEvent
	jobs        map[string]*BackgroundJob
	jobOrder    []string
}

func NewControlHub(ws *Service) *ControlHub {
	return &ControlHub{
		ws:          ws,
		subscribers: make(map[chan ControlEvent]struct{}),
		jobs:        make(map[string]*BackgroundJob),
	}
}

func randomShortID(prefix string) string {
	b := make([]byte, 6)
	_, _ = rand.Read(b)
	return prefix + "_" + hex.EncodeToString(b)
}

// Publish broadcasts a control event to all live SSE subscribers and buffers it
// for short-lived polling or late subscribers.
func (h *ControlHub) Publish(ev ControlEvent) ControlEvent {
	if ev.ID == "" {
		ev.ID = randomShortID("ctl")
	}
	if ev.CreatedAtMs == 0 {
		ev.CreatedAtMs = time.Now().UnixMilli()
	}
	h.mu.Lock()
	h.pending = append(h.pending, ev)
	if len(h.pending) > maxControlPendingEvents {
		h.pending = h.pending[len(h.pending)-maxControlPendingEvents:]
	}
	for ch := range h.subscribers {
		select {
		case ch <- ev:
		default:
		}
	}
	h.mu.Unlock()
	return ev
}

// DrainPending returns and clears buffered control events (for poll clients).
func (h *ControlHub) DrainPending() []ControlEvent {
	h.mu.Lock()
	defer h.mu.Unlock()
	if len(h.pending) == 0 {
		return []ControlEvent{}
	}
	out := make([]ControlEvent, len(h.pending))
	copy(out, h.pending)
	h.pending = h.pending[:0]
	return out
}

func (h *ControlHub) subscribe() chan ControlEvent {
	ch := make(chan ControlEvent, 32)
	h.mu.Lock()
	h.subscribers[ch] = struct{}{}
	h.mu.Unlock()
	return ch
}

func (h *ControlHub) unsubscribe(ch chan ControlEvent) {
	h.mu.Lock()
	delete(h.subscribers, ch)
	h.mu.Unlock()
	close(ch)
}

// StartJob spawns a detached local shell command inside the workspace jail and
// publishes a `job_completed` ControlEvent when it finishes.
func (h *ControlHub) StartJob(command, requestedDir, wakePrompt, wakeLabel string, maxMinutes int) (*BackgroundJob, error) {
	cmdStr := strings.TrimSpace(command)
	if cmdStr == "" {
		return nil, fmt.Errorf("empty command")
	}
	dir, err := h.ws.resolveDirErr(requestedDir)
	if err != nil {
		return nil, err
	}
	if reason := h.ws.CheckCommandGuard(cmdStr); reason != "" {
		return nil, fmt.Errorf("%s", reason)
	}
	if reason := packageInstallPreflight(cmdStr, dir); reason != "" {
		return nil, fmt.Errorf("%s", reason)
	}

	h.mu.Lock()
	runningCount := 0
	for _, j := range h.jobs {
		if j.Status == "running" {
			runningCount++
		}
	}
	if runningCount >= maxBackgroundJobs {
		h.mu.Unlock()
		return nil, fmt.Errorf("already running %d background jobs (max %d)", runningCount, maxBackgroundJobs)
	}

	dur := defaultJobMaxDuration
	if maxMinutes > 0 && maxMinutes <= 180 {
		dur = time.Duration(maxMinutes) * time.Minute
	}
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	buf := newTailBuffer(jobTailBufferBytes)
	job := &BackgroundJob{
		ID:          randomShortID("job"),
		Command:     cmdStr,
		Dir:         dir,
		Status:      "running",
		StartedAtMs: time.Now().UnixMilli(),
		WakePrompt:  strings.TrimSpace(wakePrompt),
		WakeLabel:   strings.TrimSpace(wakeLabel),
		cancel:      cancel,
		buf:         buf,
	}
	h.jobs[job.ID] = job
	h.jobOrder = append(h.jobOrder, job.ID)
	for len(h.jobOrder) > maxJobHistory {
		oldest := h.jobOrder[0]
		h.jobOrder = h.jobOrder[1:]
		if oldJob, ok := h.jobs[oldest]; ok && oldJob.Status != "running" {
			delete(h.jobs, oldest)
		}
	}
	h.mu.Unlock()

	go h.runJobProcess(ctx, job)
	return h.snapshotJob(job), nil
}

func (h *ControlHub) runJobProcess(ctx context.Context, job *BackgroundJob) {
	defer job.cancel()
	started := time.Now()
	cmd := exec.CommandContext(ctx, h.ws.ShellPath(), "-c", job.Command)
	cmd.Dir = job.Dir
	cmd.Env = h.ws.ShellEnv(job.Dir)
	HardenCommand(cmd)
	cmd.Stdout = job.buf
	cmd.Stderr = job.buf

	runErr := cmd.Run()
	elapsed := time.Since(started).Milliseconds()
	exitCode := 0
	status := "completed"
	if runErr != nil {
		if ctx.Err() == context.DeadlineExceeded {
			exitCode = 124
			status = "timed_out"
		} else if ctx.Err() == context.Canceled {
			exitCode = 137
			status = "killed"
		} else if ee, ok := runErr.(*exec.ExitError); ok {
			exitCode = ee.ExitCode()
			status = "failed"
		} else {
			exitCode = 1
			status = "failed"
			_, _ = job.buf.Write([]byte("\n" + runErr.Error()))
		}
	}

	tail := job.buf.String()
	nowMs := time.Now().UnixMilli()

	h.mu.Lock()
	job.Status = status
	job.ExitCode = exitCode
	job.EndedAtMs = nowMs
	job.DurationMs = elapsed
	job.OutputTail = tail
	wakePrompt := job.WakePrompt
	wakeLabel := job.WakeLabel
	cmdCopy := job.Command
	jobID := job.ID
	jobSnapshot := *job
	jobSnapshot.cancel = nil
	jobSnapshot.buf = nil
	hook := h.OnJobFinished
	h.mu.Unlock()

	if hook != nil {
		if suppressWake := hook(jobSnapshot); suppressWake {
			return
		}
	}

	h.Publish(ControlEvent{
		Action:      "job_completed",
		JobID:       jobID,
		Command:     cmdCopy,
		Mode:        status,
		ExitCode:    exitCode,
		DurationMs:  elapsed,
		OutputTail:  tail,
		Prompt:      wakePrompt,
		Label:       wakeLabel,
		CreatedAtMs: nowMs,
	})
}

func (h *ControlHub) snapshotJob(j *BackgroundJob) *BackgroundJob {
	h.mu.Lock()
	defer h.mu.Unlock()
	cp := *j
	if cp.Status == "running" {
		cp.DurationMs = time.Now().UnixMilli() - cp.StartedAtMs
		if j.buf != nil {
			cp.OutputTail = j.buf.String()
		}
	}
	cp.cancel = nil
	cp.buf = nil
	return &cp
}

func (h *ControlHub) ListJobs() []*BackgroundJob {
	h.mu.Lock()
	ids := append([]string(nil), h.jobOrder...)
	h.mu.Unlock()
	out := make([]*BackgroundJob, 0, len(ids))
	for i := len(ids) - 1; i >= 0; i-- {
		h.mu.Lock()
		j := h.jobs[ids[i]]
		h.mu.Unlock()
		if j != nil {
			out = append(out, h.snapshotJob(j))
		}
	}
	return out
}

func (h *ControlHub) GetJob(id string) (*BackgroundJob, bool) {
	h.mu.Lock()
	j, ok := h.jobs[strings.TrimSpace(id)]
	h.mu.Unlock()
	if !ok || j == nil {
		return nil, false
	}
	return h.snapshotJob(j), true
}

func (h *ControlHub) KillJob(id string) bool {
	h.mu.Lock()
	j, ok := h.jobs[strings.TrimSpace(id)]
	var cancel context.CancelFunc
	if ok && j != nil && j.Status == "running" {
		cancel = j.cancel
	}
	h.mu.Unlock()
	if cancel != nil {
		cancel()
		return true
	}
	return false
}

// StopAll cancels every running background job on graceful bridge shutdown.
func (h *ControlHub) StopAll() {
	h.mu.Lock()
	cancels := make([]context.CancelFunc, 0, len(h.jobs))
	for _, j := range h.jobs {
		if j != nil && j.Status == "running" && j.cancel != nil {
			cancels = append(cancels, j.cancel)
		}
	}
	h.mu.Unlock()
	for _, c := range cancels {
		c()
	}
}

// ── HTTP Handlers ───────────────────────────────────────────────────────────

func (h *ControlHub) HandleControlRequest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var ev ControlEvent
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10)).Decode(&ev); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	ev.Action = strings.TrimSpace(ev.Action)
	switch ev.Action {
	case "close_app":
		if ev.Mode == "" {
			ev.Mode = "full"
		}
		if ev.Mode != "full" && ev.Mode != "minimize" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "mode must be full or minimize"})
			return
		}
	case "schedule_clock":
		if strings.TrimSpace(ev.Prompt) == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "prompt is required"})
			return
		}
		if ev.DelayMinutes < 1 && strings.TrimSpace(ev.JobID) == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "delayMinutes >= 1 or jobId is required"})
			return
		}
		if ev.DelayMinutes > 10080 {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "delayMinutes cannot exceed 10080 (7 days)"})
			return
		}
		if ev.Mode == "" {
			if strings.TrimSpace(ev.JobID) != "" {
				ev.Mode = "light_sleep"
			} else {
				ev.Mode = "deep_sleep"
			}
		}
		switch strings.ToLower(strings.TrimSpace(ev.SessionTarget)) {
		case "", "same", "same_session", "current", "continue":
			ev.SessionTarget = "same_session"
		case "new", "new_session", "new-session", "separate", "fresh":
			ev.SessionTarget = "new_session"
		default:
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "sessionTarget must be same_session or new_session"})
			return
		}
		ev.SessionTitle = strings.TrimSpace(ev.SessionTitle)
	case "cancel_clock":
		if strings.TrimSpace(ev.ClockID) == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "clockId is required"})
			return
		}
	default:
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "unknown action: " + ev.Action})
		return
	}
	published := h.Publish(ev)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "event": published})
}

func (h *ControlHub) HandleControlPending(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"events": h.DrainPending()})
}

func (h *ControlHub) HandleControlEvents(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "streaming unsupported"})
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")

	ch := h.subscribe()
	defer h.unsubscribe(ch)

	// Flush any events queued immediately before the SSE stream connected.
	for _, ev := range h.DrainPending() {
		if raw, err := json.Marshal(ev); err == nil {
			fmt.Fprintf(w, "data: %s\n\n", raw)
		}
	}
	fmt.Fprintf(w, ": connected\n\n")
	flusher.Flush()

	keepalive := time.NewTicker(25 * time.Second)
	defer keepalive.Stop()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-keepalive.C:
			fmt.Fprintf(w, ": ping\n\n")
			flusher.Flush()
		case ev, open := <-ch:
			if !open {
				return
			}
			if raw, err := json.Marshal(ev); err == nil {
				fmt.Fprintf(w, "data: %s\n\n", raw)
				flusher.Flush()
			}
		}
	}
}

func (h *ControlHub) HandleJobsStart(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		Command    string `json:"command"`
		Dir        string `json:"dir,omitempty"`
		WakePrompt string `json:"wakePrompt,omitempty"`
		WakeLabel  string `json:"wakeLabel,omitempty"`
		MaxMinutes int    `json:"maxMinutes,omitempty"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	job, err := h.StartJob(req.Command, req.Dir, req.WakePrompt, req.WakeLabel, req.MaxMinutes)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "job": job})
}

func (h *ControlHub) HandleJobsList(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	if id := strings.TrimSpace(r.URL.Query().Get("id")); id != "" {
		job, ok := h.GetJob(id)
		if !ok {
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "job not found"})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "job": job})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "jobs": h.ListJobs()})
}

func (h *ControlHub) HandleJobsKill(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	if !h.KillJob(req.ID) {
		writeJSON(w, http.StatusNotFound, map[string]string{"error": "running job not found"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "id": req.ID})
}
