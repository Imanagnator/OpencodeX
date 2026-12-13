package swarm

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"opencodex-bridge/pkg/workspace"
)

func newTestSwarm(t *testing.T) (*Engine, *workspace.ControlHub, string) {
	t.Helper()
	root := t.TempDir()
	wsDir := filepath.Join(root, "workspace")
	if err := os.MkdirAll(wsDir, 0o755); err != nil {
		t.Fatal(err)
	}
	ws := &workspace.Service{
		PrefixDir:    root,
		HomeDir:      root,
		WorkspaceDir: wsDir,
	}
	ctrl := workspace.NewControlHub(ws)
	eng := NewEngine(ws, ctrl)
	eng.Start()
	t.Cleanup(eng.Stop)
	return eng, ctrl, wsDir
}

func waitForTaskStatus(t *testing.T, eng *Engine, taskID string, want string, timeout time.Duration) *SwarmTask {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		snap := eng.Snapshot()
		for _, task := range snap.Tasks {
			if task.ID == taskID && task.Status == want {
				return task
			}
		}
		time.Sleep(25 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for task %s to reach status %q", taskID, want)
	return nil
}

func TestSwarmSelfHealingAndPlaybookPlainEnglishReuse(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	// 1. Dispatch a task whose first command fails, forcing bot self-adjustment to fallback #1
	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:    "Build marker file",
		Goal:     "generate release marker artifact",
		Dir:      wsDir,
		Commands: []string{"false", "echo built_ok > marker.txt"},
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}

	done := waitForTaskStatus(t, eng, task.ID, "completed", 5*time.Second)
	if len(done.Attempts) != 2 {
		t.Fatalf("expected 2 attempts (1 fail + 1 recovery), got %d", len(done.Attempts))
	}
	if done.WinningCommand != "echo built_ok > marker.txt" {
		t.Fatalf("unexpected winning command: %q", done.WinningCommand)
	}

	snap := eng.Snapshot()
	if snap.Metrics.TotalAutoRecoveries < 1 {
		t.Fatalf("expected TotalAutoRecoveries >= 1, got %d", snap.Metrics.TotalAutoRecoveries)
	}
	if len(snap.Playbook) == 0 {
		t.Fatalf("expected winning pattern to be self-learned into Playbook")
	}

	// 2. Now send ONLY a plain-English goal with NO commands — Swarm must match its Playbook!
	plainTask, err := eng.DispatchTask(DispatchTaskRequest{
		Title: "Plain English reuse",
		Goal:  "generate release marker artifact",
		Dir:   wsDir,
	})
	if err != nil {
		t.Fatalf("plain-English DispatchTask failed: %v", err)
	}
	plainDone := waitForTaskStatus(t, eng, plainTask.ID, "completed", 5*time.Second)
	if plainDone.WinningCommand != "echo built_ok > marker.txt" {
		t.Fatalf("expected plain-English task to reuse learned Playbook command, got %q", plainDone.WinningCommand)
	}
}

func TestSwarmDeadEndEscalatesWithFullNotes(t *testing.T) {
	eng, ctrl, wsDir := newTestSwarm(t)

	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:      "Always failing check",
		Goal:       "verify broken endpoint",
		Dir:        wsDir,
		Commands:   []string{"echo boom1 >&2; exit 2", "echo boom2 >&2; exit 3"},
		MaxRetries: 2,
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}

	dead := waitForTaskStatus(t, eng, task.ID, "dead_end", 5*time.Second)
	if len(dead.Attempts) != 2 {
		t.Fatalf("expected 2 logged attempts before dead end, got %d", len(dead.Attempts))
	}

	events := ctrl.DrainPending()
	foundDeadEnd := false
	for _, ev := range events {
		if ev.Action == "swarm_dead_end" && ev.JobID == task.ID {
			foundDeadEnd = true
			if !strings.Contains(ev.Prompt, "boom1") || !strings.Contains(ev.Prompt, "boom2") {
				t.Fatalf("dead-end escalation prompt missing bot attempt logs: %s", ev.Prompt)
			}
		}
	}
	if !foundDeadEnd {
		t.Fatalf("expected swarm_dead_end ControlEvent to be published")
	}
}

func TestSwarmAvoidRuleSkipsBlockedCommandAndScrubsSecrets(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	if err := eng.Learn(LearnRequest{
		Kind:    "dont",
		Command: "echo bad_pattern_should_skip",
		Reason:  "Known broken flag",
		Source:  "manual",
	}); err != nil {
		t.Fatalf("Learn dont failed: %v", err)
	}

	// Secret scrubbing verification on AI observation
	eng.ObserveAIExecution(
		"push release with bearer",
		"curl -H 'Authorization: Bearer sk-secret1234567890abcd' https://example.com",
		"ok",
		false,
		120,
	)
	for _, p := range eng.Snapshot().Playbook {
		for _, c := range p.Commands {
			if strings.Contains(c, "sk-secret1234567890abcd") {
				t.Fatalf("secret leaked into Playbook command: %s", c)
			}
		}
	}

	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:    "Avoid rule verification",
		Goal:     "skip bad command and run safe fallback",
		Dir:      wsDir,
		Commands: []string{"echo bad_pattern_should_skip", "echo safe_ok"},
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}
	done := waitForTaskStatus(t, eng, task.ID, "completed", 5*time.Second)
	if done.WinningCommand != "echo safe_ok" {
		t.Fatalf("expected safe_ok to win after skipping avoided command, got %q", done.WinningCommand)
	}
}
