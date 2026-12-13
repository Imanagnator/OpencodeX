package swarm

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"opencodex-bridge/pkg/workspace"
)

const (
	defaultWorkerCount    = 3
	minWorkerCount        = 1
	maxWorkerCount        = 6
	defaultMaxRetries     = 5
	hardMaxRetries        = 10
	maxTasksRetained      = 40
	maxPlaybookPatterns   = 120
	maxAvoidRules         = 80
	maxSwarmNotes         = 120
	stepTimeout           = 10 * time.Minute
	stepOutputBufferBytes = 12 << 10
)

type recentFailure struct {
	command   string
	errSig    string
	timestamp int64
}

// Engine runs the multi-bot concurrent Agent Swarm pool, manages persistent
// DO Playbook & DON'T AvoidRule learning, records bot & AI technical notes,
// and escalates only true dead ends to wake up the AI via ControlHub.
type Engine struct {
	ws        *workspace.Service
	control   *workspace.ControlHub
	statePath string

	mu               sync.Mutex
	workerCount      int
	autoLearnEnabled bool
	workers          []*BotWorker
	tasks            map[string]*SwarmTask
	taskOrder        []string
	runningCancels   map[string]context.CancelFunc
	playbook         []PlaybookPattern
	avoidRules       []AvoidRule
	notes            []SwarmNote
	metrics          SwarmMetrics
	lastAIFailure    *recentFailure

	queueCh   chan string
	stopCh    chan struct{}
	stopOnce  sync.Once
	started   bool
	workerSeq int
}

// NewEngine initializes the Agent Swarm Engine and restores persisted tasks,
// learned Playbook patterns, AvoidRules, Field Notes, and Metrics from disk.
func NewEngine(ws *workspace.Service, control *workspace.ControlHub) *Engine {
	home := ""
	if ws != nil {
		home = ws.HomeDir
	}
	if home == "" {
		home = os.TempDir()
	}
	statePath := filepath.Join(home, ".opencodex", "swarm_state_v1.json")
	e := &Engine{
		ws:               ws,
		control:          control,
		statePath:        statePath,
		workerCount:      defaultWorkerCount,
		autoLearnEnabled: true,
		tasks:            make(map[string]*SwarmTask),
		runningCancels:   make(map[string]context.CancelFunc),
		queueCh:          make(chan string, 128),
		stopCh:           make(chan struct{}),
	}
	e.loadStateLocked()
	e.ensureWorkersLocked()
	return e
}

// Start launches the configured pool of concurrent worker bots.
func (e *Engine) Start() {
	e.mu.Lock()
	if e.started {
		e.mu.Unlock()
		return
	}
	e.started = true
	e.ensureWorkersLocked()
	workers := append([]*BotWorker(nil), e.workers...)
	// Re-enqueue any tasks that were still queued when the bridge restarted.
	var requeue []string
	for _, id := range e.taskOrder {
		if t := e.tasks[id]; t != nil && t.Status == "queued" {
			requeue = append(requeue, id)
		}
	}
	e.mu.Unlock()

	for _, w := range workers {
		go e.workerLoop(w.ID)
	}
	for _, id := range requeue {
		select {
		case e.queueCh <- id:
		default:
		}
	}
}

// Stop gracefully shuts down all worker bots and cancels active task commands.
func (e *Engine) Stop() {
	e.stopOnce.Do(func() {
		close(e.stopCh)
	})
	e.mu.Lock()
	cancels := make([]context.CancelFunc, 0, len(e.runningCancels))
	for _, c := range e.runningCancels {
		cancels = append(cancels, c)
	}
	e.mu.Unlock()
	for _, c := range cancels {
		c()
	}
}

func (e *Engine) ensureWorkersLocked() {
	if e.workerCount < minWorkerCount {
		e.workerCount = minWorkerCount
	}
	if e.workerCount > maxWorkerCount {
		e.workerCount = maxWorkerCount
	}
	for len(e.workers) < e.workerCount {
		idx := len(e.workers) + 1
		e.workers = append(e.workers, &BotWorker{
			ID:     fmt.Sprintf("bot-%d", idx),
			Name:   fmt.Sprintf("Bot-%d", idx),
			Status: "idle",
		})
	}
}

// SetConfig updates worker pool size (1..6) and automatic AI/bot learning toggle.
func (e *Engine) SetConfig(workerCount *int, autoLearn *bool) SwarmSnapshot {
	e.mu.Lock()
	spawnIDs := []string{}
	if workerCount != nil {
		n := *workerCount
		if n < minWorkerCount {
			n = minWorkerCount
		}
		if n > maxWorkerCount {
			n = maxWorkerCount
		}
		prev := len(e.workers)
		e.workerCount = n
		e.ensureWorkersLocked()
		if e.started && len(e.workers) > prev {
			for i := prev; i < len(e.workers); i++ {
				spawnIDs = append(spawnIDs, e.workers[i].ID)
			}
		}
	}
	if autoLearn != nil {
		e.autoLearnEnabled = *autoLearn
	}
	e.saveStateLocked()
	e.mu.Unlock()

	for _, id := range spawnIDs {
		go e.workerLoop(id)
	}
	return e.Snapshot()
}

// DispatchTask queues a new autonomous task for the multi-bot swarm pool.
func (e *Engine) DispatchTask(req DispatchTaskRequest) (*SwarmTask, error) {
	goal := strings.TrimSpace(req.Goal)
	title := strings.TrimSpace(req.Title)
	if goal == "" && len(req.Commands) == 0 {
		return nil, fmt.Errorf("goal or at least one command is required")
	}
	if title == "" {
		if goal != "" {
			title = goal
		} else {
			title = req.Commands[0]
		}
		if len(title) > 56 {
			title = title[:56] + "…"
		}
	}
	if goal == "" {
		goal = title
	}

	dir := ""
	if e.ws != nil {
		resolved, err := e.ws.JailResolve(req.Dir)
		if err != nil {
			return nil, err
		}
		dir = resolved
	}

	cleanCmds := make([]string, 0, len(req.Commands))
	for _, c := range req.Commands {
		trimmed := strings.TrimSpace(c)
		if trimmed != "" {
			cleanCmds = append(cleanCmds, trimmed)
		}
	}

	autoMatch := true
	if req.AutoMatchPlaybook != nil {
		autoMatch = *req.AutoMatchPlaybook
	}
	wakeOnDeadEnd := true
	if req.WakeOnDeadEnd != nil {
		wakeOnDeadEnd = *req.WakeOnDeadEnd
	}
	maxRetries := req.MaxRetries
	if maxRetries <= 0 {
		maxRetries = defaultMaxRetries
	}
	if maxRetries > hardMaxRetries {
		maxRetries = hardMaxRetries
	}
	sessionTarget := strings.ToLower(strings.TrimSpace(req.SessionTarget))
	if sessionTarget != "new_session" {
		sessionTarget = "same_session"
	}

	task := &SwarmTask{
		ID:                randomID("swm"),
		Title:             ScrubSecrets(title),
		Goal:              ScrubSecrets(goal),
		Dir:               dir,
		Commands:          cleanCmds,
		AutoMatchPlaybook: autoMatch,
		Status:            "queued",
		MaxRetries:        maxRetries,
		WakeOnDeadEnd:     wakeOnDeadEnd,
		WakeOnComplete:    req.WakeOnComplete,
		SessionTarget:     sessionTarget,
		SessionTitle:      strings.TrimSpace(req.SessionTitle),
		Attempts:          []AttemptLog{},
		CreatedAtMs:       time.Now().UnixMilli(),
	}

	e.mu.Lock()
	e.tasks[task.ID] = task
	e.taskOrder = append(e.taskOrder, task.ID)
	e.pruneTasksLocked()
	e.saveStateLocked()
	cp := cloneTask(task)
	e.mu.Unlock()

	select {
	case e.queueCh <- task.ID:
	default:
		go func(id string) {
			select {
			case e.queueCh <- id:
			case <-e.stopCh:
			}
		}(task.ID)
	}

	return cp, nil
}

// CancelTask cancels a queued or running task.
func (e *Engine) CancelTask(taskID string) bool {
	id := strings.TrimSpace(taskID)
	e.mu.Lock()
	t := e.tasks[id]
	if t == nil {
		e.mu.Unlock()
		return false
	}
	if t.Status == "queued" {
		t.Status = "cancelled"
		t.EndedAtMs = time.Now().UnixMilli()
		t.FinalNote = "Cancelled before execution"
		e.saveStateLocked()
		e.mu.Unlock()
		return true
	}
	cancel := e.runningCancels[id]
	if t.Status == "running" && cancel != nil {
		t.Status = "cancelled"
		t.FinalNote = "Cancelled by user"
		e.saveStateLocked()
		e.mu.Unlock()
		cancel()
		return true
	}
	e.mu.Unlock()
	return false
}

// RetryTask re-queues an existing dead_end, cancelled, or completed task.
func (e *Engine) RetryTask(taskID string) (*SwarmTask, error) {
	id := strings.TrimSpace(taskID)
	e.mu.Lock()
	t := e.tasks[id]
	if t == nil {
		e.mu.Unlock()
		return nil, fmt.Errorf("task %q not found", id)
	}
	if t.Status == "running" || t.Status == "queued" {
		cp := cloneTask(t)
		e.mu.Unlock()
		return cp, nil
	}
	t.Status = "queued"
	t.AssignedBotID = ""
	t.EndedAtMs = 0
	t.WinningCommand = ""
	t.FinalNote = "Re-queued for swarm retry"
	t.Attempts = []AttemptLog{}
	e.saveStateLocked()
	cp := cloneTask(t)
	e.mu.Unlock()

	select {
	case e.queueCh <- id:
	default:
	}
	return cp, nil
}

// DeleteTask removes a non-running task from history.
func (e *Engine) DeleteTask(taskID string) bool {
	id := strings.TrimSpace(taskID)
	e.mu.Lock()
	defer e.mu.Unlock()
	t := e.tasks[id]
	if t == nil || t.Status == "running" {
		return false
	}
	delete(e.tasks, id)
	next := e.taskOrder[:0]
	for _, existing := range e.taskOrder {
		if existing != id {
			next = append(next, existing)
		}
	}
	e.taskOrder = next
	e.saveStateLocked()
	return true
}

func (e *Engine) workerLoop(botID string) {
	for {
		// Respect dynamic workerCount shrinking without losing running tasks.
		if !e.isWorkerActive(botID) {
			select {
			case <-e.stopCh:
				return
			case <-time.After(1500 * time.Millisecond):
				continue
			}
		}

		select {
		case <-e.stopCh:
			return
		case taskID := <-e.queueCh:
			e.executeTask(botID, taskID)
		}
	}
}

func (e *Engine) isWorkerActive(botID string) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	for i, w := range e.workers {
		if w.ID == botID {
			return i < e.workerCount
		}
	}
	return false
}

func (e *Engine) setWorkerState(botID, status, taskID, taskTitle, command string, incComplete, incFail int) {
	e.mu.Lock()
	defer e.mu.Unlock()
	for _, w := range e.workers {
		if w.ID == botID {
			w.Status = status
			w.CurrentTaskID = taskID
			w.CurrentTaskTitle = taskTitle
			w.CurrentCommand = command
			w.CompletedCount += incComplete
			w.FailedCount += incFail
			w.LastActivityMs = time.Now().UnixMilli()
			return
		}
	}
}

func (e *Engine) executeTask(botID, taskID string) {
	e.mu.Lock()
	task := e.tasks[taskID]
	if task == nil || task.Status != "queued" {
		e.mu.Unlock()
		return
	}
	task.Status = "running"
	task.AssignedBotID = botID
	task.StartedAtMs = time.Now().UnixMilli()
	playbookSnap := append([]PlaybookPattern(nil), e.playbook...)
	avoidSnap := append([]AvoidRule(nil), e.avoidRules...)
	taskTitle := task.Title
	taskGoal := task.Goal
	taskDir := task.Dir
	explicitCmds := append([]string(nil), task.Commands...)
	autoMatch := task.AutoMatchPlaybook
	maxRetries := task.MaxRetries
	autoLearn := e.autoLearnEnabled

	ctx, cancel := context.WithCancel(context.Background())
	e.runningCancels[taskID] = cancel
	e.saveStateLocked()
	e.mu.Unlock()

	defer func() {
		cancel()
		e.mu.Lock()
		delete(e.runningCancels, taskID)
		e.mu.Unlock()
	}()

	// Build candidate strategy queue: explicit commands first, then Playbook matches.
	queue := make([]candidateStep, 0, len(explicitCmds)+4)
	queuedNorm := make(map[string]bool)
	for i, cmd := range explicitCmds {
		norm := NormalizeCommand(cmd)
		if norm == "" || queuedNorm[norm] {
			continue
		}
		if avoided := IsAvoided(norm, avoidSnap); avoided != nil {
			e.appendAttemptAndNote(taskID, AttemptLog{
				Attempt:        0,
				BotID:          botID,
				Command:        ScrubSecrets(norm),
				Strategy:       "explicit",
				ExitCode:       -1,
				ErrorSignature: avoided.ErrorSignature,
				Note:           fmt.Sprintf("Skipped known DO-NOT-DO pattern (%s)", avoided.Reason),
				TimestampMs:    time.Now().UnixMilli(),
			}, "avoid", "Skipped avoided command", fmt.Sprintf("%s skipped `%s`: %s", botID, ScrubSecrets(norm), avoided.Reason))
			continue
		}
		queuedNorm[norm] = true
		label := "Primary command"
		if i > 0 {
			label = fmt.Sprintf("Fallback pattern #%d", i)
		}
		queue = append(queue, candidateStep{Command: norm, Strategy: "explicit", Note: label})
	}

	if autoMatch {
		matches := MatchPlaybook(taskGoal, playbookSnap, avoidSnap, 4)
		for _, m := range matches {
			cmd := NormalizeCommand(strings.Join(m.Commands, " && "))
			if cmd == "" || queuedNorm[cmd] {
				continue
			}
			queuedNorm[cmd] = true
			queue = append(queue, candidateStep{
				Command:  cmd,
				Strategy: "playbook",
				Note:     fmt.Sprintf("Matched Playbook %q (won %dx)", m.Title, m.SuccessCount),
			})
		}
	}

	if len(queue) == 0 {
		e.finishDeadEnd(botID, taskID, "No executable command or matching Playbook pattern found for this plain-English goal yet. Wake AI once to solve and teach the Swarm!")
		return
	}

	tried := make(map[string]bool)
	attemptNum := 0
	var firstErrorSig string

	for len(queue) > 0 && attemptNum < maxRetries {
		if ctx.Err() != nil {
			e.setWorkerState(botID, "idle", "", "", "", 0, 0)
			return
		}
		step := queue[0]
		queue = queue[1:]
		norm := NormalizeCommand(step.Command)
		if norm == "" || tried[norm] {
			continue
		}
		tried[norm] = true
		attemptNum++

		workerStatus := "running"
		if attemptNum > 1 {
			workerStatus = "retrying"
		}
		e.setWorkerState(botID, workerStatus, taskID, taskTitle, ScrubSecrets(norm), 0, 0)

		exitCode, durMs, outTail := e.runShellStep(ctx, taskDir, norm)
		if ctx.Err() == context.Canceled {
			e.setWorkerState(botID, "idle", "", "", "", 0, 0)
			return
		}

		if exitCode == 0 {
			note := fmt.Sprintf("%s succeeded on attempt #%d (%s) in %dms", botID, attemptNum, step.Strategy, durMs)
			e.appendAttemptAndNote(taskID, AttemptLog{
				Attempt:     attemptNum,
				BotID:       botID,
				Command:     ScrubSecrets(norm),
				Strategy:    step.Strategy,
				ExitCode:    0,
				DurationMs:  durMs,
				OutputTail:  ScrubSecrets(outTail),
				Note:        note,
				TimestampMs: time.Now().UnixMilli(),
			}, "success", "Task succeeded · "+taskTitle, note)

			e.finishSuccess(botID, taskID, norm, firstErrorSig, attemptNum, durMs, autoLearn)
			return
		}

		// Failed — classify error, record notes, update learning signals, and adjust!
		errSig := ClassifyErrorSignature(exitCode, outTail)
		if firstErrorSig == "" {
			firstErrorSig = errSig
		}
		failNote := fmt.Sprintf("%s attempt #%d failed (exit %d, %s) — %s", botID, attemptNum, exitCode, errSig, step.Note)
		e.appendAttemptAndNote(taskID, AttemptLog{
			Attempt:        attemptNum,
			BotID:          botID,
			Command:        ScrubSecrets(norm),
			Strategy:       step.Strategy,
			ExitCode:       exitCode,
			DurationMs:     durMs,
			ErrorSignature: errSig,
			OutputTail:     ScrubSecrets(outTail),
			Note:           failNote,
			TimestampMs:    time.Now().UnixMilli(),
		}, "failure", fmt.Sprintf("Attempt #%d failed · %s", attemptNum, taskTitle), failNote)

		if autoLearn {
			e.recordPatternFailure(norm, errSig, failNote, "swarm_learned")
		}

		// Dynamically inject learned Error-to-Fix or deterministic recovery patterns!
		e.mu.Lock()
		latestPlaybook := append([]PlaybookPattern(nil), e.playbook...)
		latestAvoid := append([]AvoidRule(nil), e.avoidRules...)
		e.mu.Unlock()

		adjustments := SuggestAdjustments(norm, errSig, outTail, latestPlaybook, latestAvoid, tried)
		for _, adj := range adjustments {
			if !queuedNorm[adj.Command] {
				queuedNorm[adj.Command] = true
				// Prioritize immediate recovery fix ahead of generic fallback commands
				queue = append([]candidateStep{adj}, queue...)
				e.addNote("bot", "recovery", taskID, "Auto-adjusted pattern", fmt.Sprintf("%s queued recovery: %s", botID, adj.Note))
			}
		}
	}

	// All patterns and adjustments exhausted -> Dead End -> Wake AI with full notebook!
	summary := fmt.Sprintf("Hit dead end after %d attempt(s); last error=%s. Waking AI with full bot notebook.", attemptNum, firstErrorSig)
	e.finishDeadEnd(botID, taskID, summary)
}

func (e *Engine) runShellStep(parentCtx context.Context, dir, command string) (int, int64, string) {
	ctx, cancel := context.WithTimeout(parentCtx, stepTimeout)
	defer cancel()

	started := time.Now()
	shell := "/bin/sh"
	if e.ws != nil {
		shell = e.ws.ShellPath()
	}
	cmd := exec.CommandContext(ctx, shell, "-c", command)
	if dir != "" {
		cmd.Dir = dir
	}
	if e.ws != nil {
		cmd.Env = e.ws.ShellEnv(dir)
	}
	workspace.HardenCommand(cmd)
	buf := workspace.NewBoundedBuffer(stepOutputBufferBytes)
	cmd.Stdout = buf
	cmd.Stderr = buf

	err := cmd.Run()
	durMs := time.Since(started).Milliseconds()
	exitCode := 0
	if err != nil {
		if ctx.Err() == context.DeadlineExceeded {
			exitCode = 124
		} else if ctx.Err() == context.Canceled {
			exitCode = 137
		} else if ee, ok := err.(*exec.ExitError); ok {
			exitCode = ee.ExitCode()
		} else {
			exitCode = 1
			_, _ = buf.WriteString("\n" + err.Error())
		}
	}
	tail := strings.TrimSpace(buf.String())
	if len(tail) > 2000 {
		tail = "…\n" + tail[len(tail)-2000:]
	}
	return exitCode, durMs, tail
}

func (e *Engine) finishSuccess(botID, taskID, winningCmd, recoveredFromErrSig string, attempts int, durMs int64, autoLearn bool) {
	now := time.Now().UnixMilli()
	e.setWorkerState(botID, "idle", "", "", "", 1, 0)

	e.mu.Lock()
	task := e.tasks[taskID]
	if task == nil {
		e.mu.Unlock()
		return
	}
	task.Status = "completed"
	task.EndedAtMs = now
	task.WinningCommand = ScrubSecrets(winningCmd)
	if attempts > 1 {
		task.FinalNote = fmt.Sprintf("Self-healed and completed on attempt #%d using %s", attempts, ScrubSecrets(winningCmd))
		e.metrics.TotalAutoRecoveries++
	} else {
		task.FinalNote = fmt.Sprintf("Completed on attempt #1 using %s", ScrubSecrets(winningCmd))
	}
	e.metrics.TotalTasksCompleted++
	// Every autonomous task + each self-recovery retry saves an LLM round-trip.
	e.metrics.EstimatedAiCallsSaved += attempts

	if autoLearn && !IsUnsafeToAutoLearn(winningCmd) {
		e.upsertPlaybookLocked(
			task.Title,
			ExtractKeywords(task.Goal+" "+task.Title),
			[]string{ScrubSecrets(winningCmd)},
			recoveredFromErrSig,
			fmt.Sprintf("Self-learned by %s on %s", botID, task.Title),
			"swarm_learned",
			durMs,
		)
	}
	wakeOnComplete := task.WakeOnComplete
	sessionTarget := task.SessionTarget
	sessionTitle := task.SessionTitle
	title := task.Title
	finalNote := task.FinalNote
	e.saveStateLocked()
	e.mu.Unlock()

	if e.control != nil {
		ev := workspace.ControlEvent{
			Action:        "swarm_task_completed",
			JobID:         taskID,
			Label:         title,
			Command:       ScrubSecrets(winningCmd),
			Reason:        finalNote,
			ExitCode:      0,
			DurationMs:    durMs,
			SessionTarget: sessionTarget,
			SessionTitle:  sessionTitle,
			CreatedAtMs:   now,
		}
		if wakeOnComplete {
			ev.Prompt = e.BuildTaskReportPrompt(taskID, false)
		}
		e.control.Publish(ev)
	}
}

func (e *Engine) finishDeadEnd(botID, taskID, reason string) {
	now := time.Now().UnixMilli()
	e.setWorkerState(botID, "idle", "", "", "", 0, 1)

	e.mu.Lock()
	task := e.tasks[taskID]
	if task == nil {
		e.mu.Unlock()
		return
	}
	task.Status = "dead_end"
	task.EndedAtMs = now
	task.FinalNote = reason
	e.metrics.TotalDeadEnds++
	wakeOnDeadEnd := task.WakeOnDeadEnd
	sessionTarget := task.SessionTarget
	sessionTitle := task.SessionTitle
	title := task.Title
	e.addNoteLocked("bot", "dead_end", taskID, "Dead end · "+title, reason)
	e.saveStateLocked()
	e.mu.Unlock()

	if e.control != nil && wakeOnDeadEnd {
		reportPrompt := e.BuildTaskReportPrompt(taskID, true)
		e.control.Publish(workspace.ControlEvent{
			Action:        "swarm_dead_end",
			JobID:         taskID,
			Label:         "Swarm Dead End · " + title,
			Reason:        reason,
			Prompt:        reportPrompt,
			SessionTarget: sessionTarget,
			SessionTitle:  sessionTitle,
			CreatedAtMs:   now,
		})
	}
}

// BuildTaskReportPrompt formats a concise, high-signal Field Report so the
// woken-up AI sees every attempt, error signature, and bot note in one glance.
func (e *Engine) BuildTaskReportPrompt(taskID string, isDeadEnd bool) string {
	e.mu.Lock()
	task := e.tasks[taskID]
	if task == nil {
		e.mu.Unlock()
		return ""
	}
	cp := cloneTask(task)
	e.mu.Unlock()

	var b strings.Builder
	if isDeadEnd {
		fmt.Fprintf(&b, "[Agent Swarm Dead-End Escalation · %s]\n", cp.Title)
		fmt.Fprintf(&b, "Goal: %s\n", cp.Goal)
		fmt.Fprintf(&b, "Workspace: %s\n", cp.Dir)
		fmt.Fprintf(&b, "The Swarm bots tried %d attempt(s) and hit a dead end. Do NOT repeat failed commands below.\n\n", len(cp.Attempts))
	} else {
		fmt.Fprintf(&b, "[Agent Swarm Completed · %s]\n", cp.Title)
		fmt.Fprintf(&b, "Goal: %s\nWinning command: %s\n\n", cp.Goal, cp.WinningCommand)
	}
	for _, a := range cp.Attempts {
		fmt.Fprintf(&b, "Attempt #%d (%s · %s): `%s` -> exit %d (%dms)", a.Attempt, a.BotID, a.Strategy, a.Command, a.ExitCode, a.DurationMs)
		if a.ErrorSignature != "" {
			fmt.Fprintf(&b, " [%s]", a.ErrorSignature)
		}
		b.WriteString("\n")
		if a.Note != "" {
			fmt.Fprintf(&b, "  Note: %s\n", a.Note)
		}
		if a.OutputTail != "" {
			tail := a.OutputTail
			if len(tail) > 500 {
				tail = "…" + tail[len(tail)-500:]
			}
			fmt.Fprintf(&b, "  Output tail: %s\n", strings.ReplaceAll(tail, "\n", " | "))
		}
	}
	if isDeadEnd {
		b.WriteString("\nPlease diagnose the root cause, fix it, and teach the Swarm the working pattern using swarm_learn (or ocodex-ctl swarm-learn) so bots handle it automatically next time.")
	}
	return b.String()
}

// ObserveAIExecution passively captures technical commands executed by OpenCode
// or the BYOAK Harness so the Swarm learns what works, what fails, and how the
// AI recovered — automatically lowering future AI token costs.
func (e *Engine) ObserveAIExecution(goal, command, output string, isError bool, durationMs int64) {
	cleanCmd := NormalizeCommand(command)
	if cleanCmd == "" || IsUnsafeToAutoLearn(cleanCmd) {
		return
	}
	e.mu.Lock()
	if !e.autoLearnEnabled {
		e.mu.Unlock()
		return
	}
	now := time.Now().UnixMilli()
	scrubbedCmd := ScrubSecrets(cleanCmd)
	if isError {
		errSig := ClassifyErrorSignature(1, output)
		e.lastAIFailure = &recentFailure{
			command:   scrubbedCmd,
			errSig:    errSig,
			timestamp: now,
		}
		e.recordAvoidLocked(scrubbedCmd, errSig, "Observed failing AI execution: "+errSig, "ai_recorded")
		e.addNoteLocked("ai", "failure", "", "AI command failed", fmt.Sprintf("Recorded failure (%s) for `%s`", errSig, scrubbedCmd))
		e.saveStateLocked()
		e.mu.Unlock()
		return
	}

	// Success! If an AI command failed within the last 5 minutes, link this
	// successful command as an automatic Error-to-Fix recovery pattern!
	fixesErr := ""
	if e.lastAIFailure != nil && now-e.lastAIFailure.timestamp < 5*60*1000 && e.lastAIFailure.command != scrubbedCmd {
		fixesErr = e.lastAIFailure.errSig
		e.lastAIFailure = nil
	}
	title := strings.TrimSpace(goal)
	if title == "" {
		title = scrubbedCmd
	}
	if len(title) > 56 {
		title = title[:56] + "…"
	}
	triggers := ExtractKeywords(goal + " " + scrubbedCmd)
	noteBody := fmt.Sprintf("Auto-recorded working AI command `%s`", scrubbedCmd)
	if fixesErr != "" {
		noteBody += fmt.Sprintf(" (also learned fix for %s)", fixesErr)
	}
	e.upsertPlaybookLocked(title, triggers, []string{scrubbedCmd}, fixesErr, noteBody, "ai_recorded", durationMs)
	e.addNoteLocked("ai", "learned", "", "AI pattern learned · "+title, noteBody)
	e.saveStateLocked()
	e.mu.Unlock()
}

// Learn processes explicit DO patterns, DON'T avoid rules, AI observations, or notes.
func (e *Engine) Learn(req LearnRequest) error {
	kind := strings.ToLower(strings.TrimSpace(req.Kind))
	source := strings.TrimSpace(req.Source)
	if source == "" {
		source = "manual"
	}
	switch kind {
	case "observe":
		e.ObserveAIExecution(req.Goal, req.Command, req.Output, req.IsError, req.DurationMs)
		return nil
	case "do", "playbook", "pattern":
		cmds := make([]string, 0, len(req.Commands)+1)
		for _, c := range req.Commands {
			if t := NormalizeCommand(c); t != "" {
				cmds = append(cmds, ScrubSecrets(t))
			}
		}
		if len(cmds) == 0 && strings.TrimSpace(req.Command) != "" {
			cmds = append(cmds, ScrubSecrets(NormalizeCommand(req.Command)))
		}
		if len(cmds) == 0 {
			return fmt.Errorf("at least one command is required for a DO pattern")
		}
		title := strings.TrimSpace(req.Title)
		if title == "" {
			title = cmds[0]
			if len(title) > 56 {
				title = title[:56] + "…"
			}
		}
		triggers := req.Triggers
		if len(triggers) == 0 {
			triggers = ExtractKeywords(title + " " + req.Goal + " " + strings.Join(cmds, " "))
		}
		e.mu.Lock()
		e.upsertPlaybookLocked(title, triggers, cmds, strings.TrimSpace(req.FixesErrorSignature), ScrubSecrets(req.Reason), source, req.DurationMs)
		e.addNoteLocked(sourceToNoteActor(source), "learned", "", "Playbook saved · "+title, strings.Join(cmds, " && "))
		e.saveStateLocked()
		e.mu.Unlock()
		return nil
	case "dont", "don't", "avoid":
		cmd := ScrubSecrets(NormalizeCommand(req.Command))
		if cmd == "" {
			return fmt.Errorf("command is required for a DO-NOT-DO rule")
		}
		reason := strings.TrimSpace(ScrubSecrets(req.Reason))
		if reason == "" {
			reason = "Marked as DO-NOT-DO pattern"
		}
		e.mu.Lock()
		e.recordAvoidLocked(cmd, strings.TrimSpace(req.ErrorSignature), reason, source)
		e.addNoteLocked(sourceToNoteActor(source), "avoid", "", "Avoid rule saved", fmt.Sprintf("Never run `%s` (%s)", cmd, reason))
		e.saveStateLocked()
		e.mu.Unlock()
		return nil
	case "note":
		title := strings.TrimSpace(ScrubSecrets(req.Title))
		body := strings.TrimSpace(ScrubSecrets(req.Reason))
		if body == "" {
			body = strings.TrimSpace(ScrubSecrets(req.Goal))
		}
		if title == "" && body == "" {
			return fmt.Errorf("title or reason is required for a note")
		}
		if title == "" {
			title = "Technical note"
		}
		e.addNote(sourceToNoteActor(source), "learned", "", title, body)
		return nil
	default:
		return fmt.Errorf("unknown learn kind %q (use do, dont, observe, or note)", req.Kind)
	}
}

// DeletePlaybookEntry deletes either a PlaybookPattern (by ID) or AvoidRule (by ID).
func (e *Engine) DeletePlaybookEntry(id string) bool {
	target := strings.TrimSpace(id)
	e.mu.Lock()
	defer e.mu.Unlock()
	for i, p := range e.playbook {
		if p.ID == target {
			e.playbook = append(e.playbook[:i], e.playbook[i+1:]...)
			e.metrics.TotalPatternsLearned = len(e.playbook)
			e.saveStateLocked()
			return true
		}
	}
	for i, r := range e.avoidRules {
		if r.ID == target {
			e.avoidRules = append(e.avoidRules[:i], e.avoidRules[i+1:]...)
			e.metrics.TotalAvoidRules = len(e.avoidRules)
			e.saveStateLocked()
			return true
		}
	}
	return false
}

// ClearNotes clears the Swarm Field Notebook.
func (e *Engine) ClearNotes() {
	e.mu.Lock()
	e.notes = nil
	e.saveStateLocked()
	e.mu.Unlock()
}

// Snapshot returns a thread-safe copy of the full Swarm state for UI & AI tools.
func (e *Engine) Snapshot() SwarmSnapshot {
	e.mu.Lock()
	defer e.mu.Unlock()
	workers := make([]BotWorker, 0, e.workerCount)
	for i := 0; i < e.workerCount && i < len(e.workers); i++ {
		workers = append(workers, *e.workers[i])
	}
	tasks := make([]*SwarmTask, 0, len(e.taskOrder))
	for i := len(e.taskOrder) - 1; i >= 0; i-- {
		if t := e.tasks[e.taskOrder[i]]; t != nil {
			tasks = append(tasks, cloneTask(t))
		}
	}
	playbook := append([]PlaybookPattern(nil), e.playbook...)
	avoid := append([]AvoidRule(nil), e.avoidRules...)
	notes := append([]SwarmNote(nil), e.notes...)
	metrics := e.metrics
	metrics.TotalPatternsLearned = len(e.playbook)
	metrics.TotalAvoidRules = len(e.avoidRules)
	return SwarmSnapshot{
		WorkerCount:      e.workerCount,
		AutoLearnEnabled: e.autoLearnEnabled,
		Workers:          workers,
		Tasks:            tasks,
		Playbook:         playbook,
		AvoidRules:       avoid,
		Notes:            notes,
		Metrics:          metrics,
	}
}

func (e *Engine) appendAttemptAndNote(taskID string, log AttemptLog, noteKind, noteTitle, noteBody string) {
	e.mu.Lock()
	if t := e.tasks[taskID]; t != nil {
		t.Attempts = append(t.Attempts, log)
	}
	e.addNoteLocked("bot", noteKind, taskID, noteTitle, noteBody)
	e.saveStateLocked()
	e.mu.Unlock()
}

func (e *Engine) addNote(source, kind, taskID, title, body string) {
	e.mu.Lock()
	e.addNoteLocked(source, kind, taskID, title, body)
	e.saveStateLocked()
	e.mu.Unlock()
}

func (e *Engine) addNoteLocked(source, kind, taskID, title, body string) {
	note := SwarmNote{
		ID:          randomID("note"),
		Source:      source,
		Kind:        kind,
		TaskID:      taskID,
		Title:       ScrubSecrets(title),
		Body:        ScrubSecrets(body),
		TimestampMs: time.Now().UnixMilli(),
	}
	e.notes = append([]SwarmNote{note}, e.notes...)
	if len(e.notes) > maxSwarmNotes {
		e.notes = e.notes[:maxSwarmNotes]
	}
}

func (e *Engine) upsertPlaybookLocked(title string, triggers, commands []string, fixesErr, notes, source string, durMs int64) {
	now := time.Now().UnixMilli()
	cmdKey := strings.ToLower(NormalizeCommand(strings.Join(commands, " && ")))
	for i := range e.playbook {
		existingKey := strings.ToLower(NormalizeCommand(strings.Join(e.playbook[i].Commands, " && ")))
		if existingKey == cmdKey {
			p := &e.playbook[i]
			p.SuccessCount++
			p.LastUsedMs = now
			if durMs > 0 {
				if p.AvgDurationMs == 0 {
					p.AvgDurationMs = durMs
				} else {
					p.AvgDurationMs = (p.AvgDurationMs*3 + durMs) / 4
				}
			}
			if fixesErr != "" && p.FixesErrorSignature == "" {
				p.FixesErrorSignature = fixesErr
			}
			if notes != "" {
				p.Notes = notes
			}
			p.Triggers = mergeUniqueStrings(p.Triggers, triggers, 16)
			return
		}
	}

	p := PlaybookPattern{
		ID:                  randomID("pat"),
		Title:               ScrubSecrets(title),
		Triggers:            mergeUniqueStrings(nil, triggers, 16),
		Commands:            commands,
		FixesErrorSignature: fixesErr,
		Notes:               ScrubSecrets(notes),
		Source:              source,
		SuccessCount:        1,
		AvgDurationMs:       durMs,
		CreatedAtMs:         now,
		LastUsedMs:          now,
	}
	e.playbook = append([]PlaybookPattern{p}, e.playbook...)
	if len(e.playbook) > maxPlaybookPatterns {
		e.playbook = e.playbook[:maxPlaybookPatterns]
	}
	e.metrics.TotalPatternsLearned = len(e.playbook)
}

func (e *Engine) recordPatternFailure(cmd, errSig, reason, source string) {
	e.mu.Lock()
	defer e.mu.Unlock()
	normKey := strings.ToLower(NormalizeCommand(cmd))
	for i := range e.playbook {
		existingKey := strings.ToLower(NormalizeCommand(strings.Join(e.playbook[i].Commands, " && ")))
		if existingKey == normKey {
			e.playbook[i].FailCount++
		}
	}
	e.recordAvoidLocked(ScrubSecrets(cmd), errSig, reason, source)
	e.saveStateLocked()
}

func (e *Engine) recordAvoidLocked(cmd, errSig, reason, source string) {
	now := time.Now().UnixMilli()
	normKey := strings.ToLower(NormalizeCommand(cmd))
	for i := range e.avoidRules {
		if strings.ToLower(NormalizeCommand(e.avoidRules[i].CommandPattern)) == normKey {
			e.avoidRules[i].FailCount++
			e.avoidRules[i].LastSeenMs = now
			if errSig != "" {
				e.avoidRules[i].ErrorSignature = errSig
			}
			if reason != "" {
				e.avoidRules[i].Reason = reason
			}
			if source == "manual" {
				e.avoidRules[i].Source = "manual"
			}
			return
		}
	}
	rule := AvoidRule{
		ID:             randomID("avd"),
		CommandPattern: cmd,
		ErrorSignature: errSig,
		Reason:         reason,
		Source:         source,
		FailCount:      1,
		CreatedAtMs:    now,
		LastSeenMs:     now,
	}
	e.avoidRules = append([]AvoidRule{rule}, e.avoidRules...)
	if len(e.avoidRules) > maxAvoidRules {
		e.avoidRules = e.avoidRules[:maxAvoidRules]
	}
	e.metrics.TotalAvoidRules = len(e.avoidRules)
}

func (e *Engine) pruneTasksLocked() {
	for len(e.taskOrder) > maxTasksRetained {
		oldest := e.taskOrder[0]
		if t := e.tasks[oldest]; t != nil && (t.Status == "running" || t.Status == "queued") {
			break
		}
		e.taskOrder = e.taskOrder[1:]
		delete(e.tasks, oldest)
	}
}

func (e *Engine) loadStateLocked() {
	raw, err := os.ReadFile(e.statePath)
	if err != nil {
		return
	}
	var st persistedState
	if err := json.Unmarshal(raw, &st); err != nil {
		return
	}
	if st.WorkerCount >= minWorkerCount && st.WorkerCount <= maxWorkerCount {
		e.workerCount = st.WorkerCount
	}
	e.autoLearnEnabled = st.AutoLearnEnabled
	e.playbook = st.Playbook
	e.avoidRules = st.AvoidRules
	e.notes = st.Notes
	e.metrics = st.Metrics
	for _, t := range st.Tasks {
		if t == nil || t.ID == "" {
			continue
		}
		// Any task that was mid-flight when the process exited is re-queued cleanly.
		if t.Status == "running" {
			t.Status = "queued"
			t.AssignedBotID = ""
		}
		e.tasks[t.ID] = t
		e.taskOrder = append(e.taskOrder, t.ID)
	}
}

func (e *Engine) saveStateLocked() {
	dir := filepath.Dir(e.statePath)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return
	}
	tasks := make([]*SwarmTask, 0, len(e.taskOrder))
	for _, id := range e.taskOrder {
		if t := e.tasks[id]; t != nil {
			tasks = append(tasks, cloneTask(t))
		}
	}
	st := persistedState{
		Version:          1,
		WorkerCount:      e.workerCount,
		AutoLearnEnabled: e.autoLearnEnabled,
		Tasks:            tasks,
		Playbook:         e.playbook,
		AvoidRules:       e.avoidRules,
		Notes:            e.notes,
		Metrics:          e.metrics,
	}
	raw, err := json.MarshalIndent(st, "", "  ")
	if err != nil {
		return
	}
	tmp := e.statePath + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err == nil {
		_ = os.Rename(tmp, e.statePath)
	}
}

// ── HTTP Handlers ───────────────────────────────────────────────────────────

func (e *Engine) HandleState(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "swarm": e.Snapshot()})
}

func (e *Engine) HandleDispatchTask(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req DispatchTaskRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10)).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	task, err := e.DispatchTask(req)
	if err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "task": task})
}

func (e *Engine) HandleCancelTask(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	if !e.CancelTask(req.ID) {
		writeSwarmJSON(w, http.StatusNotFound, map[string]string{"error": "active task not found"})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "id": req.ID})
}

func (e *Engine) HandleRetryTask(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	task, err := e.RetryTask(req.ID)
	if err != nil {
		writeSwarmJSON(w, http.StatusNotFound, map[string]string{"error": err.Error()})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "task": task})
}

func (e *Engine) HandleDeleteTask(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	if !e.DeleteTask(req.ID) {
		writeSwarmJSON(w, http.StatusNotFound, map[string]string{"error": "finished task not found"})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "id": req.ID})
}

func (e *Engine) HandleLearn(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req LearnRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10)).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	if err := e.Learn(req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "swarm": e.Snapshot()})
}

func (e *Engine) HandleDeletePlaybook(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	if !e.DeletePlaybookEntry(req.ID) {
		writeSwarmJSON(w, http.StatusNotFound, map[string]string{"error": "entry not found"})
		return
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "id": req.ID})
}

func (e *Engine) HandleClearNotes(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	e.ClearNotes()
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (e *Engine) HandleConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
		return
	}
	var req struct {
		WorkerCount      *int  `json:"workerCount,omitempty"`
		AutoLearnEnabled *bool `json:"autoLearnEnabled,omitempty"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	snap := e.SetConfig(req.WorkerCount, req.AutoLearnEnabled)
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "swarm": snap})
}

func writeSwarmJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func randomID(prefix string) string {
	b := make([]byte, 6)
	_, _ = rand.Read(b)
	return prefix + "_" + hex.EncodeToString(b)
}

func cloneTask(t *SwarmTask) *SwarmTask {
	cp := *t
	cp.Commands = append([]string(nil), t.Commands...)
	cp.Attempts = append([]AttemptLog(nil), t.Attempts...)
	return &cp
}

func mergeUniqueStrings(base, extra []string, maxLen int) []string {
	seen := make(map[string]struct{}, len(base)+len(extra))
	out := make([]string, 0, len(base)+len(extra))
	for _, list := range [][]string{base, extra} {
		for _, item := range list {
			s := strings.ToLower(strings.TrimSpace(item))
			if s == "" {
				continue
			}
			if _, ok := seen[s]; ok {
				continue
			}
			seen[s] = struct{}{}
			out = append(out, s)
			if maxLen > 0 && len(out) >= maxLen {
				return out
			}
		}
	}
	return out
}

func sourceToNoteActor(source string) string {
	switch source {
	case "ai_recorded":
		return "ai"
	case "swarm_learned":
		return "bot"
	default:
		return "user"
	}
}
