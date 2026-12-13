package swarm

import (
	"fmt"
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
	ctrl.OnJobFinished = eng.OnBackgroundJobFinished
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

	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:    "Build marker file",
		Goal:     "generate release marker artifact",
		Dir:      wsDir,
		Commands: []string{"false", "echo built_ok > marker.txt"},
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}

	done := waitForTaskStatus(t, eng, task.ID, "recovered", 5*time.Second)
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

func TestSwarmSynonymActionVerbMatching(t *testing.T) {
	playbook := []PlaybookPattern{
		{
			ID:           "pat_build",
			Title:        "Assemble Android APK",
			Triggers:     []string{"assemble", "android", "apk"},
			Commands:     []string{"./gradlew assembleDebug"},
			SuccessCount: 3,
		},
		{
			ID:           "pat_test",
			Title:        "Run unit pytest suite",
			Triggers:     []string{"pytest", "unit", "suite"},
			Commands:     []string{"pytest -q"},
			SuccessCount: 2,
		},
	}

	// "compile the gradle package" shares zero exact words with "assemble android apk",
	// yet synonym expansion (compile/package/gradle -> act_build) matches pat_build!
	buildHits := MatchPlaybook("compile the gradle package", playbook, nil, 2)
	if len(buildHits) == 0 || buildHits[0].ID != "pat_build" {
		t.Fatalf("expected synonym match for pat_build, got %+v", buildHits)
	}

	// "verify checks" -> act_test matches pat_test!
	testHits := MatchPlaybook("verify checks", playbook, nil, 2)
	if len(testHits) == 0 || testHits[0].ID != "pat_test" {
		t.Fatalf("expected synonym match for pat_test, got %+v", testHits)
	}
}

func TestSwarmMemoryGuardFor4GBDevice(t *testing.T) {
	prof4GB := computeMemoryProfile(3850, 390)
	if prof4GB.MaxSafeWorkers != 2 {
		t.Fatalf("expected 4GB phone cap of 2 workers, got %d", prof4GB.MaxSafeWorkers)
	}
	if !prof4GB.LowMemoryNow {
		t.Fatalf("expected LowMemoryNow=true when available RAM is 390MB")
	}

	prof8GB := computeMemoryProfile(7900, 2100)
	if prof8GB.MaxSafeWorkers != 4 || prof8GB.LowMemoryNow {
		t.Fatalf("unexpected 8GB profile: %+v", prof8GB)
	}
}

func TestSwarmStructuredTechRecipesAndHardSizeCap(t *testing.T) {
	eng, _, _ := newTestSwarm(t)

	// Record structured edit recipe paired with verification check and 1-line whyNote
	ok := eng.ObserveTechRecipe(
		"file_edit",
		"Fix TTS header",
		"repair edge tts header",
		"build_or_syntax_error",
		"app/src/EdgeTtsEngine.kt",
		"val old = true",
		"val fixed = true",
		"",
		"./gradlew testDebugUnitTest",
		"Remove non-standard Authority header over HTTP/2",
		"ai_recorded",
	)
	if !ok {
		t.Fatalf("expected structured edit recipe to be stored")
	}

	// Extract ONLY fenced shell recipes from AI reply (must ignore conversational prose & placeholders)
	reply := "Here is an explanation in conversational prose that must NEVER be saved.\n\n```bash\n# comment\ncurl -H 'Authorization: Bearer <your-token>' https://example.com\n./gradlew :app:testDebugUnitTest\n```\nHope this helps!"
	saved := eng.ObserveReplyRecipes("verify android tests", reply, "ai_recorded")
	if saved != 1 {
		t.Fatalf("expected exactly 1 clean shell recipe from reply, got %d", saved)
	}

	// Verify state file stays strictly under 256 KB even under heavy recipe/note ingestion
	for i := 0; i < 80; i++ {
		eng.ObserveTechRecipe(
			"file_edit",
			fmt.Sprintf("Recipe %d", i),
			fmt.Sprintf("patch module %d", i),
			"build_or_syntax_error",
			fmt.Sprintf("src/file_%d.kt", i),
			strings.Repeat("a", 350),
			strings.Repeat("b", 450),
			"",
			"./gradlew test",
			"Bounded technical patch",
			"ai_recorded",
		)
	}
	snap := eng.Snapshot()
	if len(snap.Recipes) > maxTechRecipes {
		t.Fatalf("expected recipes capped at %d, got %d", maxTechRecipes, len(snap.Recipes))
	}
	if snap.StateSizeBytes > maxStateFileBytes {
		t.Fatalf("expected state file <= %d bytes, got %d", maxStateFileBytes, snap.StateSizeBytes)
	}
}

func TestSwarmBackgroundJobMonitoringAndAutoRecovery(t *testing.T) {
	eng, ctrl, wsDir := newTestSwarm(t)

	// Teach a specific (non-generic) Error-to-Fix pattern for missing_dependency
	// with a non-trivial file-writing command so Swarm auto-recovers the failed background job!
	if err := eng.Learn(LearnRequest{
		Kind:                "do",
		Title:               "Recover missing python module",
		Triggers:            []string{"module", "python", "bg", "build"},
		Command:             "echo recovered_bg_ok > bg_recovered.txt",
		FixesErrorSignature: "missing_dependency",
		Source:              "manual",
	}); err != nil {
		t.Fatalf("Learn failed: %v", err)
	}

	job, err := ctrl.StartJob("echo 'ModuleNotFoundError: No module named foo' >&2; exit 1", wsDir, "Check bg recovery", "BG Python Build Check", 1)
	if err != nil {
		t.Fatalf("StartJob failed: %v", err)
	}

	// Wait until Swarm intercepts the failed background job and recovers it!
	deadline := time.Now().Add(5 * time.Second)
	recovered := false
	for time.Now().Before(deadline) {
		snap := eng.Snapshot()
		if snap.Metrics.BackgroundJobsWatched >= 1 && snap.Metrics.BackgroundJobsAutoFixed >= 1 {
			for _, st := range snap.Tasks {
				if st.OriginJobID == job.ID && st.Status == "recovered" {
					recovered = true
					break
				}
			}
			if recovered {
				break
			}
		}
		time.Sleep(30 * time.Millisecond)
	}
	if !recovered {
		t.Fatalf("expected Swarm to watch and auto-recover failed background job %s with status=recovered", job.ID)
	}

	raw, err := os.ReadFile(filepath.Join(wsDir, "bg_recovered.txt"))
	if err != nil || !strings.Contains(string(raw), "recovered_bg_ok") {
		t.Fatalf("expected recovery file bg_recovered.txt to be created, err=%v", err)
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

func TestSwarmExplicitDontBlocksImmediately(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	// Even when taught with Source="ai_recorded" (e.g. CLI or AI tool),
	// explicit kind="dont" MUST set Immediate=true and block on strike #1!
	if err := eng.Learn(LearnRequest{
		Kind:    "dont",
		Command: "swarm_bad_cmd_test",
		Reason:  "Forbidden command taught via CLI/AI",
		Source:  "ai_recorded",
	}); err != nil {
		t.Fatalf("Learn dont failed: %v", err)
	}

	snap := eng.Snapshot()
	if len(snap.AvoidRules) == 0 || !snap.AvoidRules[0].Immediate {
		t.Fatalf("expected Immediate=true on explicit dont rule, got %+v", snap.AvoidRules)
	}

	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:    "Blocked on strike 1",
		Goal:     "verify immediate avoid enforcement",
		Dir:      wsDir,
		Commands: []string{"swarm_bad_cmd_test", "echo safe_fallback > ok.txt"},
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}

	done := waitForTaskStatus(t, eng, task.ID, "completed", 5*time.Second)
	if done.WinningCommand != "echo safe_fallback > ok.txt" {
		t.Fatalf("expected fallback to win, got %q", done.WinningCommand)
	}
	for _, att := range done.Attempts {
		if att.Command == "swarm_bad_cmd_test" && att.ExitCode != -1 {
			t.Fatalf("forbidden command actually executed with exit %d instead of being skipped!", att.ExitCode)
		}
	}
}

func TestSwarmGenericExitAndEchoNeverMaskFailures(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	// Teach a trivial echo fix claiming to fix exit_127 AND missing_dependency
	_ = eng.Learn(LearnRequest{
		Kind:                "do",
		Title:               "Trivial print",
		Command:             "echo SWARM-FIX-OK",
		FixesErrorSignature: "exit_127",
		Source:              "manual",
	})
	_ = eng.Learn(LearnRequest{
		Kind:                "do",
		Title:               "Trivial print dep",
		Command:             "echo SWARM-FIX-OK",
		FixesErrorSignature: "missing_dependency",
		Source:              "manual",
	})

	// Dispatch a genuinely failing command (missing binary -> command_not_found / exit 127)
	autoMatch := false
	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:             "Broken binary check",
		Goal:              "run missing tool",
		Dir:               wsDir,
		Commands:          []string{"nonexistent_binary_xyz_v502"},
		AutoMatchPlaybook: &autoMatch,
		MaxRetries:        3,
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}

	dead := waitForTaskStatus(t, eng, task.ID, "dead_end", 5*time.Second)
	for _, att := range dead.Attempts {
		if strings.Contains(att.Command, "SWARM-FIX-OK") {
			t.Fatalf("trivial echo fix falsely ran during failure recovery: %+v", att)
		}
	}
}

func TestSwarmSearchMemoryAndWhyNote(t *testing.T) {
	eng, _, _ := newTestSwarm(t)

	if err := eng.Learn(LearnRequest{
		Kind:     "do",
		Title:    "Compile Android Debug APK",
		Triggers: []string{"android", "gradle", "apk"},
		Command:  "./gradlew assembleDebug",
		Source:   "manual",
	}); err != nil {
		t.Fatalf("Learn do failed: %v", err)
	}
	if err := eng.Learn(LearnRequest{
		Kind:          "recipe",
		RecipeKind:    "file_edit",
		Title:         "Fix Edge TTS WebSocket Headers",
		FilePath:      "app/src/main/java/dev/ocodex/engine/EdgeTtsEngine.kt",
		OldSnippet:    "val a = 1",
		NewSnippet:    "val a = 2",
		VerifyCommand: "./gradlew :app:testDebugUnitTest",
		WhyNote:       "Carrier IPv6 proxies drop permessage-deflate frames",
		Source:        "manual",
	}); err != nil {
		t.Fatalf("Learn recipe failed: %v", err)
	}

	res := eng.Search("edge tts ipv6", 5)
	if len(res.Recipes) == 0 {
		t.Fatalf("expected Search to find Edge TTS recipe via WhyNote/title, got %+v", res)
	}
	if !strings.Contains(res.Recipes[0].WhyNote, "IPv6") {
		t.Fatalf("expected WhyNote to be preserved on recipe, got %q", res.Recipes[0].WhyNote)
	}

	buildRes := eng.Search("build apk", 5)
	if len(buildRes.Playbook) == 0 || buildRes.Playbook[0].Title != "Compile Android Debug APK" {
		t.Fatalf("expected synonym Search to find Android APK Playbook, got %+v", buildRes.Playbook)
	}
}

func TestSwarmRecipeVerifyEnforcedFailAndPass(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	// 1. Recipe whose command exits 0, but --verify checks an absent file -> MUST dead_end!
	if err := eng.Learn(LearnRequest{
		Kind:          "recipe",
		RecipeKind:    "shell_recipe",
		Title:         "Zebra verify failure recipe",
		Triggers:      []string{"zebracheckfail"},
		Command:       "echo RAN-CMD",
		VerifyCommand: "test -f /definitely/absent/zebra_v503",
		Source:        "manual",
	}); err != nil {
		t.Fatalf("Learn recipe failed: %v", err)
	}

	failTask, err := eng.DispatchTask(DispatchTaskRequest{
		Title:      "Verify must fail",
		Goal:       "zebracheckfail",
		Dir:        wsDir,
		MaxRetries: 2,
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}
	dead := waitForTaskStatus(t, eng, failTask.ID, "dead_end", 5*time.Second)
	sawVerifyFail := false
	for _, a := range dead.Attempts {
		if a.Strategy == "verify" && a.ExitCode != 0 {
			sawVerifyFail = true
		}
	}
	if !sawVerifyFail {
		t.Fatalf("expected failed verify attempt to be recorded before dead_end, got %+v", dead.Attempts)
	}

	// 2. Recipe whose command creates the expected artifact -> verify passes -> completed!
	if err := eng.Learn(LearnRequest{
		Kind:          "recipe",
		RecipeKind:    "shell_recipe",
		Title:         "Artifact create and verify",
		Triggers:      []string{"zebracheckpass"},
		Command:       "touch verified_ok.flag",
		VerifyCommand: "test -f verified_ok.flag",
		Source:        "manual",
	}); err != nil {
		t.Fatalf("Learn passing recipe failed: %v", err)
	}

	passTask, err := eng.DispatchTask(DispatchTaskRequest{
		Title:      "Verify must pass",
		Goal:       "zebracheckpass",
		Dir:        wsDir,
		MaxRetries: 2,
	})
	if err != nil {
		t.Fatalf("DispatchTask pass failed: %v", err)
	}
	done := waitForTaskStatus(t, eng, passTask.ID, "completed", 5*time.Second)
	sawVerifyPass := false
	for _, a := range done.Attempts {
		if a.Strategy == "verify" && a.ExitCode == 0 {
			sawVerifyPass = true
		}
	}
	if !sawVerifyPass {
		t.Fatalf("expected passing verify attempt to be recorded on completed task, got %+v", done.Attempts)
	}
}

func TestSwarmRecipeExplicitTriggerPreservedAndMatches(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	if err := eng.Learn(LearnRequest{
		Kind:          "recipe",
		RecipeKind:    "shell_recipe",
		Title:         "Custom Build Step",
		Triggers:      []string{"zzzuniquetrigger"},
		Command:       "touch unique_trigger_ran.txt",
		VerifyCommand: "test -f unique_trigger_ran.txt",
		Source:        "manual",
	}); err != nil {
		t.Fatalf("Learn recipe failed: %v", err)
	}

	snap := eng.Snapshot()
	if len(snap.Recipes) == 0 {
		t.Fatalf("expected recipe to be saved")
	}
	foundTrigger := false
	for _, trig := range snap.Recipes[0].Triggers {
		if trig == "zzzuniquetrigger" {
			foundTrigger = true
		}
	}
	if !foundTrigger {
		t.Fatalf("expected explicit trigger zzzuniquetrigger to be preserved, got %+v", snap.Recipes[0].Triggers)
	}

	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:      "Trigger match test",
		Goal:       "zzzuniquetrigger",
		Dir:        wsDir,
		MaxRetries: 2,
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}
	done := waitForTaskStatus(t, eng, task.ID, "completed", 5*time.Second)
	if done.WinningCommand != "touch unique_trigger_ran.txt" {
		t.Fatalf("expected recipe command to run via explicit trigger, got %q", done.WinningCommand)
	}
}

func TestSwarmNoTriggerPollutionAndLegacyCleanup(t *testing.T) {
	eng, _, wsDir := newTestSwarm(t)

	// 1. Teach a specific Playbook pattern and confirm unrelated "neg verify fail" does NOT match it.
	if err := eng.Learn(LearnRequest{
		Kind:     "do",
		Title:    "Go unit tests",
		Triggers: []string{"golang", "tests"},
		Command:  "touch ran_go_tests.flag",
		Source:   "manual",
	}); err != nil {
		t.Fatalf("Learn do failed: %v", err)
	}

	noMatch := MatchPlaybook("neg verify fail", eng.Snapshot().Playbook, nil, 4)
	if len(noMatch) != 0 {
		t.Fatalf("expected unrelated 'neg verify fail' not to match Go tests Playbook, got %+v", noMatch)
	}

	// 2. Running the same command with an unrelated task title must NOT pollute its triggers.
	task, err := eng.DispatchTask(DispatchTaskRequest{
		Title:    "Completely Unrelated Banner",
		Goal:     "banana umbrella volcano",
		Dir:      wsDir,
		Commands: []string{"touch ran_go_tests.flag"},
	})
	if err != nil {
		t.Fatalf("DispatchTask failed: %v", err)
	}
	_ = waitForTaskStatus(t, eng, task.ID, "completed", 5*time.Second)

	for _, p := range eng.Snapshot().Playbook {
		for _, trig := range p.Triggers {
			if trig == "banana" || trig == "volcano" {
				t.Fatalf("passive reuse polluted Playbook triggers with %q: %+v", trig, p.Triggers)
			}
		}
	}

	// 3. Trivial echo command must NEVER be auto-learned into Playbook.
	echoTask, err := eng.DispatchTask(DispatchTaskRequest{
		Title:    "Echo noise",
		Goal:     "print hello banner",
		Dir:      wsDir,
		Commands: []string{"echo SWARM-FIX-OK"},
	})
	if err != nil {
		t.Fatalf("DispatchTask echo failed: %v", err)
	}
	_ = waitForTaskStatus(t, eng, echoTask.ID, "completed", 5*time.Second)
	for _, p := range eng.Snapshot().Playbook {
		if strings.Contains(strings.Join(p.Commands, " "), "SWARM-FIX-OK") {
			t.Fatalf("trivial echo command should not be auto-learned into Playbook: %+v", p)
		}
	}

	// 4. Legacy pre-v5.0.2 state with generic exit_7 fix & non-manual echo must be sanitized on load.
	eng.mu.Lock()
	eng.playbook = append(eng.playbook,
		PlaybookPattern{
			ID:                  "legacy_echo",
			Title:               "Legacy echo",
			Commands:            []string{"echo LEGACY-FIX"},
			FixesErrorSignature: "exit_7",
			Source:              "swarm_learned",
			SuccessCount:        3,
		},
		PlaybookPattern{
			ID:                  "legacy_manual_generic",
			Title:               "Legacy manual generic",
			Commands:            []string{"./gradlew test"},
			FixesErrorSignature: "exit_1",
			Source:              "manual",
			SuccessCount:        2,
		},
	)
	eng.saveStateLocked()
	eng.mu.Unlock()

	eng.mu.Lock()
	dirty := eng.sanitizeLegacyStateLocked()
	eng.mu.Unlock()
	if !dirty {
		t.Fatalf("expected sanitizeLegacyStateLocked to clean legacy entries")
	}
	for _, p := range eng.Snapshot().Playbook {
		if p.ID == "legacy_echo" {
			t.Fatalf("expected non-manual legacy echo pattern to be pruned")
		}
		if p.ID == "legacy_manual_generic" && p.FixesErrorSignature != "" {
			t.Fatalf("expected generic exit_1 FixesErrorSignature to be stripped, got %q", p.FixesErrorSignature)
		}
	}
}


