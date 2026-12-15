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
	"sort"
	"strconv"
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
	maxTasksRetained      = 36
	maxPlaybookPatterns   = 100
	maxTechRecipes        = 60
	maxAvoidRules         = 80
	maxSwarmNotes         = 100
	maxStateFileBytes     = 256 * 1024 // 256 KB hard ceiling so swarm_state_v1.json stays fast & compact
	maxOldSnippetBytes    = 400
	maxNewSnippetBytes    = 500
	maxRecipeCommandBytes = 300
	maxRecipeWhyBytes     = 140
	stepTimeout           = 10 * time.Minute
	stepOutputBufferBytes = 12 << 10
)

type recentFailure struct {
	command   string
	errSig    string
	timestamp int64
}

// Engine runs the multi-bot concurrent Agent Swarm pool, manages persistent
// DO Playbook, Structured Technical Recipes & DON'T AvoidRules, monitors local
// background jobs, and escalates only true dead ends to wake up the AI.
type Engine struct {
	ws        *workspace.Service
	control   *workspace.ControlHub
	statePath string

	mu                sync.Mutex
	workerCount       int
	maxSafeWorkers    int
	deviceRamMb       int
	autoLearnEnabled  bool
	autoRecoverBgJobs bool
	stateSizeBytes    int
	workers           []*BotWorker
	tasks             map[string]*SwarmTask
	taskOrder         []string
	runningCancels    map[string]context.CancelFunc
	playbook          []PlaybookPattern
	recipes           []TechRecipe
	avoidRules        []AvoidRule
	notes             []SwarmNote
	metrics           SwarmMetrics
	lastAIFailure     *recentFailure

	lowMemGate chan struct{}
	queueCh    chan string
	stopCh     chan struct{}
	stopOnce   sync.Once
	started    bool
}

// NewEngine initializes the Agent Swarm Engine and restores persisted tasks,
// learned Playbook patterns, Technical Recipes, AvoidRules, Field Notes, and Metrics.
func NewEngine(ws *workspace.Service, control *workspace.ControlHub) *Engine {
	home := ""
	if ws != nil {
		home = ws.HomeDir
	}
	if home == "" {
		home = os.TempDir()
	}
	mem := DetectMemoryProfile()
	initWorkers := defaultWorkerCount
	if initWorkers > mem.MaxSafeWorkers {
		initWorkers = mem.MaxSafeWorkers
	}
	if initWorkers < minWorkerCount {
		initWorkers = minWorkerCount
	}

	statePath := filepath.Join(home, ".opencodex", "swarm_state_v1.json")
	e := &Engine{
		ws:                ws,
		control:           control,
		statePath:         statePath,
		workerCount:       initWorkers,
		maxSafeWorkers:    mem.MaxSafeWorkers,
		deviceRamMb:       mem.TotalMB,
		autoLearnEnabled:  true,
		autoRecoverBgJobs: true,
		tasks:             make(map[string]*SwarmTask),
		runningCancels:    make(map[string]context.CancelFunc),
		lowMemGate:        make(chan struct{}, 1),
		queueCh:           make(chan string, 128),
		stopCh:            make(chan struct{}),
	}
	e.loadStateLocked()
	// Clamp restored worker count to the device's RAM-safe ceiling.
	if e.workerCount > e.maxSafeWorkers {
		e.workerCount = e.maxSafeWorkers
	}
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
	if e.maxSafeWorkers < minWorkerCount {
		e.maxSafeWorkers = minWorkerCount
	}
	if e.workerCount < minWorkerCount {
		e.workerCount = minWorkerCount
	}
	if e.workerCount > e.maxSafeWorkers {
		e.workerCount = e.maxSafeWorkers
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

// SetConfig updates RAM-clamped worker pool size, auto-learning, and background job auto-recovery.
func (e *Engine) SetConfig(workerCount *int, autoLearn *bool, autoRecoverBgJobs *bool) SwarmSnapshot {
	e.mu.Lock()
	spawnIDs := []string{}
	if workerCount != nil {
		n := *workerCount
		if n < minWorkerCount {
			n = minWorkerCount
		}
		if n > e.maxSafeWorkers {
			n = e.maxSafeWorkers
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
	if autoRecoverBgJobs != nil {
		e.autoRecoverBgJobs = *autoRecoverBgJobs
	}
	e.saveStateLocked()
	e.mu.Unlock()

	for _, id := range spawnIDs {
		go e.workerLoop(id)
	}
	return e.Snapshot()
}

// OnBackgroundJobFinished is wired into workspace.ControlHub so Agent Swarm
// passively monitors EVERY local background job, records its success/failure
// patterns into the Playbook/Avoid rules, and optionally auto-recovers failed
// jobs before waking the AI (returning suppressWake=true while recovering).
func (e *Engine) OnBackgroundJobFinished(job workspace.BackgroundJob) bool {
	cmd := NormalizeCommand(job.Command)
	if cmd == "" {
		return false
	}
	scrubbedCmd := ScrubSecrets(cmd)

	e.mu.Lock()
	e.metrics.BackgroundJobsWatched++
	autoLearn := e.autoLearnEnabled
	autoRecover := e.autoRecoverBgJobs
	playbookSnap := append([]PlaybookPattern(nil), e.playbook...)
	avoidSnap := append([]AvoidRule(nil), e.avoidRules...)
	e.mu.Unlock()

	if job.Status == "completed" && job.ExitCode == 0 {
		if autoLearn && !IsUnsafeToAutoLearn(cmd) {
			goal := strings.TrimSpace(job.WakeLabel)
			if goal == "" {
				goal = scrubbedCmd
			}
			e.mu.Lock()
			e.upsertPlaybookLocked(
				truncateTitle("BG · "+goal),
				ExtractKeywords(goal+" "+scrubbedCmd),
				[]string{scrubbedCmd},
				"",
				fmt.Sprintf("Recorded from completed background job %s (%dms)", job.ID, job.DurationMs),
				"swarm_learned",
				job.DurationMs,
			)
			e.addNoteLocked("bot", "bg_job", job.ID, "Background job succeeded", fmt.Sprintf("Watched %s (`%s`) succeed in %dms and saved to Playbook", job.ID, scrubbedCmd, job.DurationMs))
			e.saveStateLocked()
			e.mu.Unlock()
		}
		return false
	}

	// Ignore explicit user cancellations.
	if job.Status == "killed" {
		return false
	}

	errSig := ClassifyErrorSignature(job.ExitCode, job.OutputTail)
	if autoLearn {
		e.recordPatternFailure(cmd, errSig, fmt.Sprintf("Background job %s failed (%s)", job.ID, errSig), "swarm_learned")
	}
	e.addNote("bot", "bg_job", job.ID, fmt.Sprintf("Background job failed (%s)", errSig), fmt.Sprintf("Job %s (`%s`) exited %d", job.ID, scrubbedCmd, job.ExitCode))

	if !autoRecover {
		return false
	}

	// Check whether Swarm has a concrete, non-duplicate recovery strategy before waking AI!
	tried := map[string]bool{cmd: true}
	adjustments := SuggestAdjustments(cmd, job.WakeLabel+" "+cmd, errSig, job.OutputTail, playbookSnap, avoidSnap, tried)
	recoveryCmds := make([]string, 0, len(adjustments)+2)
	seen := map[string]bool{cmd: true}
	for _, adj := range adjustments {
		if !seen[adj.Command] {
			seen[adj.Command] = true
			recoveryCmds = append(recoveryCmds, adj.Command)
		}
	}
	// Also check if Playbook has an alternative command for the same job label/goal
	if job.WakeLabel != "" {
		for _, m := range MatchPlaybook(job.WakeLabel, playbookSnap, avoidSnap, 2) {
			joined := NormalizeCommand(strings.Join(m.Commands, " && "))
			if joined != "" && !seen[joined] {
				seen[joined] = true
				recoveryCmds = append(recoveryCmds, joined)
			}
		}
	}

	if len(recoveryCmds) == 0 {
		// No known recovery strategy — let normal job_completed wake the AI immediately.
		return false
	}

	wakeDead := true
	autoMatch := false
	title := strings.TrimSpace(job.WakeLabel)
	if title == "" {
		title = "Recover " + truncateTitle(scrubbedCmd)
	} else {
		title = "Recover · " + title
	}
	goal := strings.TrimSpace(job.WakePrompt)
	if goal == "" {
		goal = fmt.Sprintf("Auto-recover failed background job %s (%s): %s", job.ID, errSig, scrubbedCmd)
	}

	task, err := e.DispatchTask(DispatchTaskRequest{
		Title:             title,
		Goal:              goal,
		Dir:               job.Dir,
		Commands:          recoveryCmds,
		AutoMatchPlaybook: &autoMatch,
		MaxRetries:        4,
		WakeOnDeadEnd:     &wakeDead,
		WakeOnComplete:    strings.TrimSpace(job.WakePrompt) != "",
		OriginJobID:       job.ID,
	})
	if err != nil {
		return false
	}

	// Seed attempt #0 with the failed background job context so the woken AI has full history.
	e.appendAttemptAndNote(task.ID, AttemptLog{
		Attempt:        0,
		BotID:          "bg-monitor",
		Command:        scrubbedCmd,
		Strategy:       "bg_recovery",
		ExitCode:       job.ExitCode,
		DurationMs:     job.DurationMs,
		ErrorSignature: errSig,
		OutputTail:     ScrubSecrets(tailText(job.OutputTail, 800)),
		Note:           fmt.Sprintf("Original background job %s failed (%s); Swarm intercepting to auto-recover before waking AI", job.ID, errSig),
		TimestampMs:    time.Now().UnixMilli(),
	}, "recovery", "Intercepted failed background job", fmt.Sprintf("Swarm spawned %s with %d recovery command(s) for failed job %s", task.ID, len(recoveryCmds), job.ID))

	return true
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
			title = truncateTitle(goal)
		} else {
			title = truncateTitle(req.Commands[0])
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
		VerifyCommand:     ScrubSecrets(NormalizeCommand(req.VerifyCommand)),
		AutoMatchPlaybook: autoMatch,
		Status:            "queued",
		MaxRetries:        maxRetries,
		WakeOnDeadEnd:     wakeOnDeadEnd,
		WakeOnComplete:    req.WakeOnComplete,
		SessionTarget:     sessionTarget,
		SessionTitle:      strings.TrimSpace(req.SessionTitle),
		OriginJobID:       strings.TrimSpace(req.OriginJobID),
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
	recipeSnap := append([]TechRecipe(nil), e.recipes...)
	avoidSnap := append([]AvoidRule(nil), e.avoidRules...)
	taskTitle := task.Title
	taskGoal := task.Goal
	taskDir := task.Dir
	taskVerifyCmd := NormalizeCommand(task.VerifyCommand)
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

	queue := make([]candidateStep, 0, len(explicitCmds)+6)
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
		queue = append(queue, candidateStep{
			Command:       norm,
			VerifyCommand: taskVerifyCmd,
			Strategy:      "explicit",
			Note:          label,
		})
	}

	if autoMatch {
		// Match structured shell/verify recipes first when a recipe explicitly matches
		// (so recipe VerifyCommand is always preserved and enforced).
		for _, r := range MatchTechRecipes(taskGoal, "", recipeSnap, 2) {
			candidateCmd := NormalizeCommand(r.Command)
			verifyCmd := NormalizeCommand(r.VerifyCommand)
			if candidateCmd == "" {
				candidateCmd = verifyCmd
				verifyCmd = ""
			}
			if verifyCmd == "" {
				verifyCmd = taskVerifyCmd
			}
			if verifyCmd == candidateCmd {
				verifyCmd = ""
			}
			if candidateCmd == "" || queuedNorm[candidateCmd] || IsAvoided(candidateCmd, avoidSnap) != nil {
				continue
			}
			queuedNorm[candidateCmd] = true
			queue = append(queue, candidateStep{
				Command:       candidateCmd,
				VerifyCommand: verifyCmd,
				Strategy:      "playbook",
				Note:          fmt.Sprintf("Matched Technical Recipe %q", r.Title),
			})
		}
		matches := MatchPlaybook(taskGoal, playbookSnap, avoidSnap, 4)
		for _, m := range matches {
			cmd := NormalizeCommand(strings.Join(m.Commands, " && "))
			if cmd == "" || queuedNorm[cmd] {
				continue
			}
			queuedNorm[cmd] = true
			queue = append(queue, candidateStep{
				Command:       cmd,
				VerifyCommand: taskVerifyCmd,
				Strategy:      "playbook",
				Note:          fmt.Sprintf("Matched Playbook %q (won %dx)", m.Title, m.SuccessCount),
			})
		}
	}

	if len(queue) == 0 {
		e.finishDeadEnd(botID, taskID, "No executable command or matching Playbook/Recipe found for this plain-English goal yet. Wake AI once to solve and teach the Swarm!")
		return
	}

	tried := make(map[string]bool)
	attemptNum := 0
	primaryAttemptFailed := false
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
			verifyCmd := NormalizeCommand(step.VerifyCommand)
			if verifyCmd != "" && verifyCmd != norm {
				if avoided := IsAvoided(verifyCmd, avoidSnap); avoided != nil {
					primaryAttemptFailed = true
					if firstErrorSig == "" {
						firstErrorSig = "verify_failed"
					}
					vNote := fmt.Sprintf("Verification command `%s` is blocked by DO-NOT-DO rule (%s)", ScrubSecrets(verifyCmd), avoided.Reason)
					e.appendAttemptAndNote(taskID, AttemptLog{
						Attempt:        attemptNum,
						BotID:          botID,
						Command:        ScrubSecrets(verifyCmd),
						Strategy:       "verify",
						ExitCode:       -1,
						ErrorSignature: "verify_failed",
						Note:           vNote,
						TimestampMs:    time.Now().UnixMilli(),
					}, "failure", fmt.Sprintf("Verification blocked · %s", taskTitle), vNote)
					continue
				}

				e.setWorkerState(botID, workerStatus, taskID, taskTitle, "verify: "+ScrubSecrets(verifyCmd), 0, 0)
				vExit, vDur, vOut := e.runShellStep(ctx, taskDir, verifyCmd)
				if ctx.Err() == context.Canceled {
					e.setWorkerState(botID, "idle", "", "", "", 0, 0)
					return
				}
				if vExit != 0 {
					primaryAttemptFailed = true
					vErrSig := "verify_failed"
					if firstErrorSig == "" {
						firstErrorSig = vErrSig
					}
					cmdNote := fmt.Sprintf("%s ran attempt #%d (%s) exit 0 in %dms, proceeding to verification", botID, attemptNum, step.Strategy, durMs)
					e.appendAttemptAndNote(taskID, AttemptLog{
						Attempt:     attemptNum,
						BotID:       botID,
						Command:     ScrubSecrets(norm),
						Strategy:    step.Strategy,
						ExitCode:    0,
						DurationMs:  durMs,
						OutputTail:  ScrubSecrets(outTail),
						Note:        cmdNote,
						TimestampMs: time.Now().UnixMilli(),
					}, "failure", fmt.Sprintf("Command exited 0, checking verify · %s", taskTitle), cmdNote)

					failVerifyNote := fmt.Sprintf("%s verification FAILED (exit %d) for `%s` — rejecting completion", botID, vExit, ScrubSecrets(verifyCmd))
					e.appendAttemptAndNote(taskID, AttemptLog{
						Attempt:        attemptNum,
						BotID:          botID,
						Command:        ScrubSecrets(verifyCmd),
						Strategy:       "verify",
						ExitCode:       vExit,
						DurationMs:     vDur,
						ErrorSignature: vErrSig,
						OutputTail:     ScrubSecrets(vOut),
						Note:           failVerifyNote,
						TimestampMs:    time.Now().UnixMilli(),
					}, "failure", fmt.Sprintf("Verification failed · %s", taskTitle), failVerifyNote)
					continue
				}

				// Both primary command and verification command succeeded!
				cmdNote := fmt.Sprintf("%s succeeded on attempt #%d (%s) in %dms", botID, attemptNum, step.Strategy, durMs)
				e.appendAttemptAndNote(taskID, AttemptLog{
					Attempt:     attemptNum,
					BotID:       botID,
					Command:     ScrubSecrets(norm),
					Strategy:    step.Strategy,
					ExitCode:    0,
					DurationMs:  durMs,
					OutputTail:  ScrubSecrets(outTail),
					Note:        cmdNote,
					TimestampMs: time.Now().UnixMilli(),
				}, "success", "Task succeeded · "+taskTitle, cmdNote)

				passVerifyNote := fmt.Sprintf("%s verification PASSED (exit 0) in %dms: `%s`", botID, vDur, ScrubSecrets(verifyCmd))
				e.appendAttemptAndNote(taskID, AttemptLog{
					Attempt:     attemptNum,
					BotID:       botID,
					Command:     ScrubSecrets(verifyCmd),
					Strategy:    "verify",
					ExitCode:    0,
					DurationMs:  vDur,
					OutputTail:  ScrubSecrets(vOut),
					Note:        passVerifyNote,
					TimestampMs: time.Now().UnixMilli(),
				}, "success", "Verification passed · "+taskTitle, passVerifyNote)

				e.finishSuccess(botID, taskID, norm, step.Strategy, firstErrorSig, attemptNum, primaryAttemptFailed, durMs+vDur, autoLearn)
				return
			}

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

			e.finishSuccess(botID, taskID, norm, step.Strategy, firstErrorSig, attemptNum, primaryAttemptFailed, durMs, autoLearn)
			return
		}

		primaryAttemptFailed = true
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

		e.mu.Lock()
		latestPlaybook := append([]PlaybookPattern(nil), e.playbook...)
		latestAvoid := append([]AvoidRule(nil), e.avoidRules...)
		e.mu.Unlock()

		adjustments := SuggestAdjustments(norm, taskGoal, errSig, outTail, latestPlaybook, latestAvoid, tried)
		for _, adj := range adjustments {
			if !queuedNorm[adj.Command] {
				queuedNorm[adj.Command] = true
				queue = append([]candidateStep{adj}, queue...)
				e.addNote("bot", "recovery", taskID, "Auto-adjusted pattern", fmt.Sprintf("%s queued recovery: %s", botID, adj.Note))
			}
		}
	}

	summary := fmt.Sprintf("Hit dead end after %d attempt(s); last error=%s. Waking AI with full bot notebook.", attemptNum, firstErrorSig)
	e.finishDeadEnd(botID, taskID, summary)
}

func (e *Engine) runShellStep(parentCtx context.Context, dir, command string) (int, int64, string) {
	if e.ws != nil {
		if reason := e.ws.CheckCommandGuard(command); reason != "" {
			return 126, 0, reason
		}
	}
	// On low available RAM (< 450 MB, e.g. 4 GB Android phone in Light Sleep),
	// serialize subprocess launches through lowMemGate to avoid Android LMK OOM kills.
	heldMemGate := false
	if DetectMemoryProfile().LowMemoryNow {
		select {
		case e.lowMemGate <- struct{}{}:
			heldMemGate = true
		case <-parentCtx.Done():
			return 137, 0, "cancelled while waiting for RAM headroom"
		}
	}
	if heldMemGate {
		defer func() { <-e.lowMemGate }()
	}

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
	tail := tailText(strings.TrimSpace(buf.String()), 1600)
	return exitCode, durMs, tail
}

func (e *Engine) finishSuccess(botID, taskID, winningCmd, winningStrategy, recoveredFromErrSig string, attempts int, primaryAttemptFailed bool, durMs int64, autoLearn bool) {
	now := time.Now().UnixMilli()
	e.setWorkerState(botID, "idle", "", "", "", 1, 0)

	e.mu.Lock()
	task := e.tasks[taskID]
	if task == nil {
		e.mu.Unlock()
		return
	}
	wasRecovered := primaryAttemptFailed || winningStrategy == "error_fix" || winningStrategy == "auto_adjust" || task.OriginJobID != ""
	if wasRecovered {
		task.Status = "recovered"
		task.FinalNote = fmt.Sprintf("Recovered on attempt #%d (%s) using %s", attempts, winningStrategy, ScrubSecrets(winningCmd))
		e.metrics.TotalAutoRecoveries++
		if task.OriginJobID != "" {
			e.metrics.BackgroundJobsAutoFixed++
		}
	} else {
		task.Status = "completed"
		task.FinalNote = fmt.Sprintf("Completed on attempt #1 using %s", ScrubSecrets(winningCmd))
	}
	task.EndedAtMs = now
	task.WinningCommand = ScrubSecrets(winningCmd)
	e.metrics.TotalTasksCompleted++
	e.metrics.EstimatedAiCallsSaved += attempts

	if autoLearn && !IsUnsafeToAutoLearn(winningCmd) && !IsTrivialNoOpCommand(winningCmd) {
		bindErrSig := recoveredFromErrSig
		if IsGenericErrorSignature(bindErrSig) {
			bindErrSig = ""
		}
		e.upsertPlaybookLocked(
			task.Title,
			ExtractKeywords(task.Goal+" "+task.Title),
			[]string{ScrubSecrets(winningCmd)},
			bindErrSig,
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

// BuildTaskReportPrompt formats a concise, high-signal Field Report (including
// matching Structured Technical Recipes) so the woken-up AI sees every attempt,
// error signature, prior file fix, and bot note in one glance.
func (e *Engine) BuildTaskReportPrompt(taskID string, isDeadEnd bool) string {
	e.mu.Lock()
	task := e.tasks[taskID]
	if task == nil {
		e.mu.Unlock()
		return ""
	}
	cp := cloneTask(task)
	recipeSnap := append([]TechRecipe(nil), e.recipes...)
	e.mu.Unlock()

	var b strings.Builder
	if isDeadEnd {
		fmt.Fprintf(&b, "[Agent Swarm Dead-End Escalation · %s]\n", cp.Title)
		fmt.Fprintf(&b, "Goal: %s\n", cp.Goal)
		fmt.Fprintf(&b, "Workspace: %s\n", cp.Dir)
		fmt.Fprintf(&b, "The Swarm bots tried %d attempt(s) and hit a dead end. Do NOT repeat failed commands below.\n\n", len(cp.Attempts))
	} else if cp.Status == "recovered" {
		fmt.Fprintf(&b, "[Agent Swarm Recovered · %s]\n", cp.Title)
		fmt.Fprintf(&b, "Goal: %s\nRecovery command: %s\n\n", cp.Goal, cp.WinningCommand)
	} else {
		fmt.Fprintf(&b, "[Agent Swarm Completed · %s]\n", cp.Title)
		fmt.Fprintf(&b, "Goal: %s\nWinning command: %s\n\n", cp.Goal, cp.WinningCommand)
	}
	lastErrSig := ""
	for _, a := range cp.Attempts {
		if a.ErrorSignature != "" {
			lastErrSig = a.ErrorSignature
		}
		fmt.Fprintf(&b, "Attempt #%d (%s · %s): `%s` -> exit %d (%dms)", a.Attempt, a.BotID, a.Strategy, a.Command, a.ExitCode, a.DurationMs)
		if a.ErrorSignature != "" {
			fmt.Fprintf(&b, " [%s]", a.ErrorSignature)
		}
		b.WriteString("\n")
		if a.Note != "" {
			fmt.Fprintf(&b, "  Note: %s\n", a.Note)
		}
		if a.OutputTail != "" {
			tail := tailText(a.OutputTail, 450)
			fmt.Fprintf(&b, "  Output tail: %s\n", strings.ReplaceAll(tail, "\n", " | "))
		}
	}
	if isDeadEnd {
		matchedRecipes := MatchTechRecipes(cp.Goal, lastErrSig, recipeSnap, 3)
		if len(matchedRecipes) > 0 {
			b.WriteString("\nRelevant Structured Technical Recipes from prior fixes:\n")
			for _, r := range matchedRecipes {
				fmt.Fprintf(&b, "- [%s] %s", r.Kind, r.Title)
				if r.FilePath != "" {
					fmt.Fprintf(&b, " (%s)", r.FilePath)
				}
				if r.VerifyCommand != "" {
					fmt.Fprintf(&b, " · verify: `%s`", r.VerifyCommand)
				}
				if r.WhyNote != "" {
					fmt.Fprintf(&b, " · why: %s", r.WhyNote)
				}
				b.WriteString("\n")
			}
		}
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
		e.recordAvoidLocked(scrubbedCmd, errSig, "Observed failing AI execution: "+errSig, "ai_recorded", false)
		e.addNoteLocked("ai", "failure", "", "AI command failed", fmt.Sprintf("Recorded failure (%s) for `%s`", errSig, scrubbedCmd))
		e.saveStateLocked()
		e.mu.Unlock()
		return
	}

	if IsTrivialNoOpCommand(scrubbedCmd) {
		e.mu.Unlock()
		return
	}
	fixesErr := ""
	if e.lastAIFailure != nil && now-e.lastAIFailure.timestamp < 5*60*1000 && e.lastAIFailure.command != scrubbedCmd {
		candidateErr := e.lastAIFailure.errSig
		e.lastAIFailure = nil
		if !IsGenericErrorSignature(candidateErr) {
			fixesErr = candidateErr
		}
	}
	title := strings.TrimSpace(goal)
	if title == "" {
		title = scrubbedCmd
	}
	title = truncateTitle(title)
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

// ObserveTechRecipe records a strictly structured, bounded technical recipe
// (file edit diff, small config write, or verified shell command — NEVER raw
// conversational prose) into persistent Swarm memory.
func (e *Engine) ObserveTechRecipe(
	recipeKind, title, goal, errSig, filePath, oldSnippet, newSnippet, command, verifyCmd, whyNote, source string,
) bool {
	return e.ObserveTechRecipeWithTriggers(
		recipeKind, title, goal, nil, errSig, filePath, oldSnippet, newSnippet, command, verifyCmd, whyNote, source,
	)
}

// ObserveTechRecipeWithTriggers is like ObserveTechRecipe but preserves caller-
// supplied explicit trigger keywords verbatim instead of overwriting them with
// auto-extracted title/command words.
func (e *Engine) ObserveTechRecipeWithTriggers(
	recipeKind, title, goal string,
	explicitTriggers []string,
	errSig, filePath, oldSnippet, newSnippet, command, verifyCmd, whyNote, source string,
) bool {
	kind := strings.ToLower(strings.TrimSpace(recipeKind))
	if kind == "" {
		switch {
		case strings.TrimSpace(oldSnippet) != "" && strings.TrimSpace(filePath) != "":
			kind = "file_edit"
		case strings.TrimSpace(newSnippet) != "" && strings.TrimSpace(filePath) != "":
			kind = "file_write"
		default:
			kind = "shell_recipe"
		}
	}
	cleanPath := strings.TrimSpace(filePath)
	cleanOld := capString(ScrubSecrets(strings.TrimSpace(oldSnippet)), maxOldSnippetBytes)
	cleanNew := capString(ScrubSecrets(strings.TrimSpace(newSnippet)), maxNewSnippetBytes)
	cleanCmd := capString(ScrubSecrets(NormalizeCommand(command)), maxRecipeCommandBytes)
	cleanVerify := capString(ScrubSecrets(NormalizeCommand(verifyCmd)), maxRecipeCommandBytes)
	cleanWhy := capString(ScrubSecrets(strings.Join(strings.Fields(strings.TrimSpace(whyNote)), " ")), maxRecipeWhyBytes)

	if cleanCmd != "" && IsUnsafeToAutoLearn(cleanCmd) {
		return false
	}
	if cleanVerify != "" && IsUnsafeToAutoLearn(cleanVerify) {
		cleanVerify = ""
	}
	// Require concrete technical payload (never empty or prose-only records)
	switch kind {
	case "file_edit":
		if cleanPath == "" || cleanOld == "" || cleanNew == "" || cleanOld == cleanNew {
			return false
		}
	case "file_write":
		if cleanPath == "" || cleanNew == "" {
			return false
		}
	case "shell_recipe":
		if cleanCmd == "" {
			return false
		}
	default:
		return false
	}

	e.mu.Lock()
	defer e.mu.Unlock()
	if source == "ai_recorded" && !e.autoLearnEnabled {
		return false
	}
	if source == "" {
		source = "ai_recorded"
	}

	// Auto-link recent AI failure signature if caller didn't pass one explicitly.
	resolvedErr := strings.TrimSpace(errSig)
	now := time.Now().UnixMilli()
	if resolvedErr == "" && e.lastAIFailure != nil && now-e.lastAIFailure.timestamp < 5*60*1000 {
		resolvedErr = e.lastAIFailure.errSig
	}

	cleanTitle := strings.TrimSpace(ScrubSecrets(title))
	if cleanTitle == "" {
		if cleanPath != "" {
			cleanTitle = fmt.Sprintf("%s %s", strings.ReplaceAll(kind, "_", " "), filepath.Base(cleanPath))
		} else {
			cleanTitle = cleanCmd
		}
	}
	cleanTitle = truncateTitle(cleanTitle)

	var triggers []string
	if len(explicitTriggers) > 0 {
		triggers = mergeUniqueStrings(nil, explicitTriggers, 12)
	}
	if len(triggers) == 0 {
		triggers = ExtractKeywords(goal + " " + cleanTitle + " " + cleanPath + " " + cleanCmd + " " + cleanVerify + " " + cleanWhy)
		if len(triggers) > 12 {
			triggers = triggers[:12]
		}
	}

	e.upsertTechRecipeLocked(TechRecipe{
		Kind:           kind,
		Title:          cleanTitle,
		Triggers:       triggers,
		ErrorSignature: resolvedErr,
		FilePath:       cleanPath,
		OldSnippet:     cleanOld,
		NewSnippet:     cleanNew,
		Command:        cleanCmd,
		VerifyCommand:  cleanVerify,
		WhyNote:        cleanWhy,
		Source:         source,
	})
	e.addNoteLocked(sourceToNoteActor(source), "learned", "", "Recipe saved · "+cleanTitle, recipeSummaryLine(kind, cleanPath, cleanCmd, cleanVerify, resolvedErr))
	e.saveStateLocked()
	return true
}

// ObserveReplyRecipes extracts ONLY safe, single-line fenced shell recipes from
// an AI reply (zero conversational prose) and records them as structured recipes.
func (e *Engine) ObserveReplyRecipes(goal, replyText, source string) int {
	cmds := ExtractShellRecipesFromReply(replyText)
	saved := 0
	for _, cmd := range cmds {
		if e.ObserveTechRecipe("shell_recipe", truncateTitle(goal), goal, "", "", "", "", cmd, "", "", source) {
			saved++
		}
	}
	return saved
}

// Learn processes explicit DO patterns, DON'T avoid rules, structured Recipes, AI observations, or notes.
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
	case "recipe", "code_recipe":
		if !e.ObserveTechRecipeWithTriggers(
			req.RecipeKind,
			req.Title,
			req.Goal,
			req.Triggers,
			firstNonEmpty(req.ErrorSignature, req.FixesErrorSignature),
			req.FilePath,
			req.OldSnippet,
			req.NewSnippet,
			req.Command,
			req.VerifyCommand,
			firstNonEmpty(req.WhyNote, req.Reason),
			source,
		) {
			return fmt.Errorf("structured recipe requires a valid file diff/write or safe shell command")
		}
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
			title = truncateTitle(cmds[0])
		}
		triggers := req.Triggers
		if len(triggers) == 0 {
			triggers = ExtractKeywords(title + " " + req.Goal + " " + strings.Join(cmds, " "))
		}
		fixesErr := strings.TrimSpace(req.FixesErrorSignature)
		if IsGenericErrorSignature(fixesErr) || IsTrivialNoOpCommand(strings.Join(cmds, " && ")) {
			fixesErr = ""
		}
		e.mu.Lock()
		e.upsertPlaybookLocked(title, triggers, cmds, fixesErr, ScrubSecrets(req.Reason), source, req.DurationMs)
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
		// Explicit DO-NOT-DO rules (from UI, ocodex-ctl, or AI swarm_learn)
		// take effect immediately on strike #1.
		e.recordAvoidLocked(cmd, strings.TrimSpace(req.ErrorSignature), reason, source, true)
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
		e.addNote(sourceToNoteActor(source), "learned", "", title, capString(body, 280))
		return nil
	default:
		return fmt.Errorf("unknown learn kind %q (use do, dont, recipe, observe, or note)", req.Kind)
	}
}

// DeletePlaybookEntry deletes a PlaybookPattern, TechRecipe, or AvoidRule by ID.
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
	for i, r := range e.recipes {
		if r.ID == target {
			e.recipes = append(e.recipes[:i], e.recipes[i+1:]...)
			e.metrics.TotalTechRecipes = len(e.recipes)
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
	mem := DetectMemoryProfile()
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
	recipes := append([]TechRecipe(nil), e.recipes...)
	avoid := append([]AvoidRule(nil), e.avoidRules...)
	notes := append([]SwarmNote(nil), e.notes...)
	metrics := e.metrics
	metrics.TotalPatternsLearned = len(e.playbook)
	metrics.TotalTechRecipes = len(e.recipes)
	metrics.TotalAvoidRules = len(e.avoidRules)
	return SwarmSnapshot{
		WorkerCount:       e.workerCount,
		MaxSafeWorkers:    e.maxSafeWorkers,
		DeviceRamMb:       e.deviceRamMb,
		RamGuardActive:    e.maxSafeWorkers <= 2 || mem.LowMemoryNow,
		AutoLearnEnabled:  e.autoLearnEnabled,
		AutoRecoverBgJobs: e.autoRecoverBgJobs,
		StateSizeBytes:    e.stateSizeBytes,
		Workers:           workers,
		Tasks:             tasks,
		Playbook:          playbook,
		Recipes:           recipes,
		AvoidRules:        avoid,
		Notes:             notes,
		Metrics:           metrics,
	}
}

// Search performs a fast, $0-cost local search across Playbook, TechRecipes,
// AvoidRules, and Field Notes.
func (e *Engine) Search(query string, limit int) SwarmSearchResult {
	e.mu.Lock()
	playbook := append([]PlaybookPattern(nil), e.playbook...)
	recipes := append([]TechRecipe(nil), e.recipes...)
	avoid := append([]AvoidRule(nil), e.avoidRules...)
	notes := append([]SwarmNote(nil), e.notes...)
	e.mu.Unlock()
	return SearchMemory(query, playbook, recipes, avoid, notes, limit)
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
		Title:       truncateTitle(ScrubSecrets(title)),
		Body:        capString(ScrubSecrets(body), 320),
		TimestampMs: time.Now().UnixMilli(),
	}
	e.notes = append([]SwarmNote{note}, e.notes...)
	if len(e.notes) > maxSwarmNotes {
		e.notes = e.notes[:maxSwarmNotes]
	}
}

func (e *Engine) upsertTechRecipeLocked(in TechRecipe) {
	now := time.Now().UnixMilli()
	sigKey := strings.ToLower(in.Kind + "|" + in.FilePath + "|" + NormalizeCommand(in.OldSnippet) + "|" + NormalizeCommand(in.NewSnippet) + "|" + NormalizeCommand(in.Command))
	for i := range e.recipes {
		r := &e.recipes[i]
		existingKey := strings.ToLower(r.Kind + "|" + r.FilePath + "|" + NormalizeCommand(r.OldSnippet) + "|" + NormalizeCommand(r.NewSnippet) + "|" + NormalizeCommand(r.Command))
		if existingKey == sigKey {
			r.SuccessCount++
			r.LastUsedMs = now
			if in.VerifyCommand != "" {
				r.VerifyCommand = in.VerifyCommand
			}
			if in.WhyNote != "" {
				r.WhyNote = in.WhyNote
			}
			if in.ErrorSignature != "" && r.ErrorSignature == "" {
				r.ErrorSignature = in.ErrorSignature
			}
			if in.Source == "manual" && len(in.Triggers) > 0 {
				r.Triggers = mergeUniqueStrings(r.Triggers, in.Triggers, 12)
			}
			return
		}
	}
	in.ID = randomID("rcp")
	in.SuccessCount = 1
	in.CreatedAtMs = now
	in.LastUsedMs = now
	e.recipes = append([]TechRecipe{in}, e.recipes...)
	if len(e.recipes) > maxTechRecipes {
		// Keep highest-value recipes (SuccessCount + recency)
		sort.Slice(e.recipes, func(i, j int) bool {
			if e.recipes[i].SuccessCount != e.recipes[j].SuccessCount {
				return e.recipes[i].SuccessCount > e.recipes[j].SuccessCount
			}
			return e.recipes[i].LastUsedMs > e.recipes[j].LastUsedMs
		})
		e.recipes = e.recipes[:maxTechRecipes]
	}
	e.metrics.TotalTechRecipes = len(e.recipes)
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
			if notes != "" && source == "manual" {
				p.Notes = capString(ScrubSecrets(notes), 200)
			}
			// Only explicit manual edits may widen an existing pattern's triggers;
			// passive reuses never pollute triggers with unrelated task words.
			if source == "manual" && len(triggers) > 0 {
				p.Triggers = mergeUniqueStrings(p.Triggers, triggers, 16)
			}
			return
		}
	}

	p := PlaybookPattern{
		ID:                  randomID("pat"),
		Title:               truncateTitle(ScrubSecrets(title)),
		Triggers:            mergeUniqueStrings(nil, triggers, 16),
		Commands:            commands,
		FixesErrorSignature: fixesErr,
		Notes:               capString(ScrubSecrets(notes), 200),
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
	e.recordAvoidLocked(ScrubSecrets(cmd), errSig, capString(reason, 200), source, false)
	e.saveStateLocked()
}

func (e *Engine) recordAvoidLocked(cmd, errSig, reason, source string, immediate bool) {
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
				e.avoidRules[i].Reason = capString(reason, 200)
			}
			if source == "manual" {
				e.avoidRules[i].Source = "manual"
			}
			if immediate {
				e.avoidRules[i].Immediate = true
			}
			return
		}
	}
	rule := AvoidRule{
		ID:             randomID("avd"),
		CommandPattern: cmd,
		ErrorSignature: errSig,
		Reason:         capString(reason, 200),
		Source:         source,
		Immediate:      immediate || source == "manual",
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
	e.stateSizeBytes = len(raw)
	var st persistedState
	if err := json.Unmarshal(raw, &st); err != nil {
		return
	}
	if st.WorkerCount >= minWorkerCount && st.WorkerCount <= maxWorkerCount {
		e.workerCount = st.WorkerCount
	}
	e.autoLearnEnabled = st.AutoLearnEnabled
	if st.AutoRecoverBgJobs != nil {
		e.autoRecoverBgJobs = *st.AutoRecoverBgJobs
	}
	e.playbook = st.Playbook
	e.recipes = st.Recipes
	e.avoidRules = st.AvoidRules
	e.notes = st.Notes
	e.metrics = st.Metrics
	for _, t := range st.Tasks {
		if t == nil || t.ID == "" {
			continue
		}
		if t.Status == "running" {
			t.Status = "queued"
			t.AssignedBotID = ""
		}
		e.tasks[t.ID] = t
		e.taskOrder = append(e.taskOrder, t.ID)
	}
	if e.sanitizeLegacyStateLocked() {
		e.saveStateLocked()
	}
}

// sanitizeLegacyStateLocked cleans up noisy pre-v5.0.2 Playbook entries loaded
// from existing on-device swarm_state_v1.json files (strips generic exit_N
// error bindings and drops non-manual trivial no-op echo patterns).
func (e *Engine) sanitizeLegacyStateLocked() bool {
	dirty := false
	cleaned := make([]PlaybookPattern, 0, len(e.playbook))
	for _, p := range e.playbook {
		joined := strings.Join(p.Commands, " && ")
		if p.Source != "manual" && IsTrivialNoOpCommand(joined) {
			dirty = true
			continue
		}
		if p.FixesErrorSignature != "" && (IsGenericErrorSignature(p.FixesErrorSignature) || IsTrivialNoOpCommand(joined)) {
			p.FixesErrorSignature = ""
			dirty = true
		}
		cleaned = append(cleaned, p)
	}
	if dirty {
		e.playbook = cleaned
		e.metrics.TotalPatternsLearned = len(e.playbook)
	}
	return dirty
}

func (e *Engine) buildPersistedStateLocked() persistedState {
	tasks := make([]*SwarmTask, 0, len(e.taskOrder))
	for _, id := range e.taskOrder {
		if t := e.tasks[id]; t != nil {
			tasks = append(tasks, cloneTask(t))
		}
	}
	autoRec := e.autoRecoverBgJobs
	return persistedState{
		Version:           2,
		WorkerCount:       e.workerCount,
		AutoLearnEnabled:  e.autoLearnEnabled,
		AutoRecoverBgJobs: &autoRec,
		Tasks:             tasks,
		Playbook:          e.playbook,
		Recipes:           e.recipes,
		AvoidRules:        e.avoidRules,
		Notes:             e.notes,
		Metrics:           e.metrics,
	}
}

// saveStateLocked persists swarm_state_v1.json atomically and enforces the
// 256 KB hard size cap by pruning lowest-priority entries if the JSON grows large.
func (e *Engine) saveStateLocked() {
	dir := filepath.Dir(e.statePath)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return
	}
	raw, err := json.Marshal(e.buildPersistedStateLocked())
	if err != nil {
		return
	}
	// Hard-cap pruning loop: keep swarm_state_v1.json strictly <= 256 KB.
	for pass := 0; len(raw) > maxStateFileBytes && pass < 8; pass++ {
		pruned := false
		// 1. Trim verbose attempt OutputTails from older finished tasks
		for _, id := range e.taskOrder {
			if t := e.tasks[id]; t != nil && t.Status != "running" && t.Status != "queued" {
				for i := range t.Attempts {
					if len(t.Attempts[i].OutputTail) > 200 {
						t.Attempts[i].OutputTail = tailText(t.Attempts[i].OutputTail, 200)
						pruned = true
					}
				}
			}
		}
		// 2. Drop oldest notes in halves
		if len(e.notes) > 20 {
			e.notes = e.notes[:len(e.notes)/2]
			pruned = true
		}
		// 3. Drop oldest finished tasks
		if len(e.taskOrder) > 10 {
			removed := 0
			nextOrder := make([]string, 0, len(e.taskOrder))
			for _, id := range e.taskOrder {
				t := e.tasks[id]
				if removed < 6 && t != nil && t.Status != "running" && t.Status != "queued" {
					delete(e.tasks, id)
					removed++
					pruned = true
					continue
				}
				nextOrder = append(nextOrder, id)
			}
			e.taskOrder = nextOrder
		}
		// 4. Trim lowest-value recipes & playbook patterns if still above 256 KB
		if len(raw) > maxStateFileBytes && len(e.recipes) > 15 {
			e.recipes = e.recipes[:len(e.recipes)-10]
			e.metrics.TotalTechRecipes = len(e.recipes)
			pruned = true
		}
		if len(raw) > maxStateFileBytes && len(e.playbook) > 25 {
			e.playbook = e.playbook[:len(e.playbook)-10]
			e.metrics.TotalPatternsLearned = len(e.playbook)
			pruned = true
		}
		if !pruned {
			break
		}
		raw, err = json.Marshal(e.buildPersistedStateLocked())
		if err != nil {
			return
		}
	}
	e.stateSizeBytes = len(raw)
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

func (e *Engine) HandleSearch(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeSwarmJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		q = strings.TrimSpace(r.URL.Query().Get("query"))
	}
	limit := 6
	if rawLim := strings.TrimSpace(r.URL.Query().Get("limit")); rawLim != "" {
		if n, err := strconv.Atoi(rawLim); err == nil && n > 0 {
			limit = n
		}
	}
	writeSwarmJSON(w, http.StatusOK, map[string]any{"ok": true, "results": e.Search(q, limit)})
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
		WorkerCount       *int  `json:"workerCount,omitempty"`
		AutoLearnEnabled  *bool `json:"autoLearnEnabled,omitempty"`
		AutoRecoverBgJobs *bool `json:"autoRecoverBgJobs,omitempty"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeSwarmJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	snap := e.SetConfig(req.WorkerCount, req.AutoLearnEnabled, req.AutoRecoverBgJobs)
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

func truncateTitle(s string) string {
	s = strings.TrimSpace(s)
	if len(s) > 64 {
		return s[:64] + "…"
	}
	return s
}

func capString(s string, maxBytes int) string {
	if maxBytes <= 0 || len(s) <= maxBytes {
		return s
	}
	return s[:maxBytes]
}

func tailText(s string, maxBytes int) string {
	if maxBytes <= 0 || len(s) <= maxBytes {
		return s
	}
	return "…\n" + s[len(s)-maxBytes:]
}

func firstNonEmpty(a, b string) string {
	if strings.TrimSpace(a) != "" {
		return strings.TrimSpace(a)
	}
	return strings.TrimSpace(b)
}

func recipeSummaryLine(kind, filePath, cmd, verifyCmd, errSig string) string {
	parts := []string{kind}
	if filePath != "" {
		parts = append(parts, filePath)
	}
	if cmd != "" {
		parts = append(parts, "`"+cmd+"`")
	}
	if verifyCmd != "" {
		parts = append(parts, "verify:`"+verifyCmd+"`")
	}
	if errSig != "" {
		parts = append(parts, "fixes:"+errSig)
	}
	return strings.Join(parts, " · ")
}
