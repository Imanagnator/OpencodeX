package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

// runCtlCLI exposes OpencodeX app-control, Agent Clock, and background job
// endpoints to OpenCode (via `$PREFIX/bin/ocodex-ctl`) using zero external
// dependencies (no curl/jq required). Uses the scoped OCODEX_CONTROL_TOKEN.
func runCtlCLI(args []string) int {
	if len(args) == 0 || args[0] == "-h" || args[0] == "--help" || args[0] == "help" {
		printCtlUsage()
		return 0
	}
	port := strings.TrimSpace(os.Getenv("OCODEX_BRIDGE_PORT"))
	if port == "" {
		port = "1244"
	}
	token := strings.TrimSpace(os.Getenv("OCODEX_CONTROL_TOKEN"))
	baseURL := "http://127.0.0.1:" + port

	sub := args[0]
	subArgs := args[1:]
	switch sub {
	case "close":
		fs := flag.NewFlagSet("close", flag.ContinueOnError)
		reason := fs.String("reason", "Task completed", "reason shown to user")
		mode := fs.String("mode", "full", "full | minimize")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		return postCtlJSON(baseURL+"/api/bridge/control/request", token, map[string]any{
			"action": "close_app",
			"reason": *reason,
			"mode":   *mode,
		})
	case "clock":
		fs := flag.NewFlagSet("clock", flag.ContinueOnError)
		delay := fs.Int("delay", 10, "delay in minutes (1..10080)")
		prompt := fs.String("prompt", "", "prompt to auto-send on wake-up")
		label := fs.String("label", "Agent Clock", "short display label")
		mode := fs.String("mode", "deep_sleep", "deep_sleep | light_sleep")
		jobID := fs.String("job", "", "optional background job id to watch")
		closeAfter := fs.Bool("close-after", false, "hint to close again after wake-up")
		sessionTarget := fs.String("session", "same_session", "same_session (default) | new_session")
		sessionTitle := fs.String("session-title", "", "optional custom title when --session new_session")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		if strings.TrimSpace(*prompt) == "" {
			fmt.Fprintln(os.Stderr, "ocodex-ctl clock: --prompt is required")
			return 2
		}
		return postCtlJSON(baseURL+"/api/bridge/control/request", token, map[string]any{
			"action":         "schedule_clock",
			"delayMinutes":   *delay,
			"prompt":         *prompt,
			"label":          *label,
			"mode":           *mode,
			"jobId":          *jobID,
			"closeAfterWake": *closeAfter,
			"sessionTarget":  *sessionTarget,
			"sessionTitle":   *sessionTitle,
		})
	case "job-start":
		fs := flag.NewFlagSet("job-start", flag.ContinueOnError)
		cmdStr := fs.String("cmd", "", "shell command to run in background")
		dir := fs.String("dir", "", "optional working directory")
		wakePrompt := fs.String("wake-prompt", "", "prompt to auto-send when finished")
		label := fs.String("label", "", "short label")
		backupMin := fs.Int("backup-delay", 0, "optional backup timer in minutes")
		sessionTarget := fs.String("session", "same_session", "same_session (default) | new_session")
		sessionTitle := fs.String("session-title", "", "optional custom title when --session new_session")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		if strings.TrimSpace(*cmdStr) == "" {
			fmt.Fprintln(os.Stderr, "ocodex-ctl job-start: --cmd is required")
			return 2
		}
		respBody, code := doCtlHTTP("POST", baseURL+"/api/bridge/jobs/start", token, map[string]any{
			"command":    *cmdStr,
			"dir":        *dir,
			"wakePrompt": *wakePrompt,
			"wakeLabel":  *label,
		})
		fmt.Println(respBody)
		if code != 0 {
			return code
		}
		if strings.TrimSpace(*wakePrompt) != "" {
			var parsed struct {
				Job struct {
					ID string `json:"id"`
				} `json:"job"`
			}
			if json.Unmarshal([]byte(respBody), &parsed) == nil && parsed.Job.ID != "" {
				lbl := strings.TrimSpace(*label)
				if lbl == "" {
					lbl = *cmdStr
					if len(lbl) > 48 {
						lbl = lbl[:48] + "…"
					}
				}
				_ = postCtlJSON(baseURL+"/api/bridge/control/request", token, map[string]any{
					"action":        "schedule_clock",
					"mode":          "light_sleep",
					"label":         lbl,
					"prompt":        *wakePrompt,
					"delayMinutes":  *backupMin,
					"jobId":         parsed.Job.ID,
					"command":       *cmdStr,
					"sessionTarget": *sessionTarget,
					"sessionTitle":  *sessionTitle,
				})
			}
		}
		return 0
	case "job-list":
		respBody, code := doCtlHTTP("GET", baseURL+"/api/bridge/jobs", token, nil)
		fmt.Println(respBody)
		return code
	case "job-kill":
		fs := flag.NewFlagSet("job-kill", flag.ContinueOnError)
		id := fs.String("id", "", "job id")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		if strings.TrimSpace(*id) == "" {
			fmt.Fprintln(os.Stderr, "ocodex-ctl job-kill: --id is required")
			return 2
		}
		return postCtlJSON(baseURL+"/api/bridge/jobs/kill", token, map[string]any{"id": *id})
	case "swarm-add":
		fs := flag.NewFlagSet("swarm-add", flag.ContinueOnError)
		title := fs.String("title", "", "short task title")
		goal := fs.String("goal", "", "plain-English task goal (auto-matches learned Playbook)")
		cmdStr := fs.String("cmd", "", "optional primary shell command")
		altStr := fs.String("alt", "", "optional fallback commands separated by ;;")
		verifyCmd := fs.String("verify", "", "optional verification command that must exit 0 after the task command succeeds")
		dir := fs.String("dir", "", "optional workspace directory")
		retries := fs.Int("retries", 5, "max retry attempts (1..10)")
		wakeComplete := fs.Bool("wake-on-complete", false, "also wake AI when bots succeed (off by default to save AI cost)")
		sessionTarget := fs.String("session", "same_session", "same_session | new_session")
		sessionTitle := fs.String("session-title", "", "optional custom title when --session new_session")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		var cmds []string
		if strings.TrimSpace(*cmdStr) != "" {
			cmds = append(cmds, strings.TrimSpace(*cmdStr))
		}
		if strings.TrimSpace(*altStr) != "" {
			for _, part := range strings.Split(*altStr, ";;") {
				if p := strings.TrimSpace(part); p != "" {
					cmds = append(cmds, p)
				}
			}
		}
		if strings.TrimSpace(*goal) == "" && len(cmds) == 0 {
			fmt.Fprintln(os.Stderr, "ocodex-ctl swarm-add: --goal or --cmd is required")
			return 2
		}
		return postCtlJSON(baseURL+"/api/bridge/swarm/tasks", token, map[string]any{
			"title":          *title,
			"goal":           *goal,
			"dir":            *dir,
			"commands":       cmds,
			"verifyCommand":  strings.TrimSpace(*verifyCmd),
			"maxRetries":     *retries,
			"wakeOnComplete": *wakeComplete,
			"sessionTarget":  *sessionTarget,
			"sessionTitle":   *sessionTitle,
		})
	case "swarm-status":
		fs := flag.NewFlagSet("swarm-status", flag.ContinueOnError)
		summary := fs.Bool("summary", false, "print compact phone/AI-friendly overview instead of full JSON")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		respBody, code := doCtlHTTP("GET", baseURL+"/api/bridge/swarm/state", token, nil)
		if code != 0 || !*summary {
			fmt.Println(respBody)
			return code
		}
		printSwarmSummary(respBody)
		return 0
	case "swarm-search":
		fs := flag.NewFlagSet("swarm-search", flag.ContinueOnError)
		query := fs.String("query", "", "search query across Playbook, Recipes, AvoidRules, and Notes")
		limit := fs.Int("limit", 6, "max results per category (1..20)")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		q := strings.TrimSpace(*query)
		if q == "" && fs.NArg() > 0 {
			q = strings.TrimSpace(strings.Join(fs.Args(), " "))
		}
		endpoint := baseURL + "/api/bridge/swarm/search?q=" + url.QueryEscape(q) + "&limit=" + strconv.Itoa(*limit)
		respBody, code := doCtlHTTP("GET", endpoint, token, nil)
		fmt.Println(respBody)
		return code
	case "swarm-learn":
		fs := flag.NewFlagSet("swarm-learn", flag.ContinueOnError)
		kind := fs.String("type", "do", "do | dont | recipe | note")
		recipeKind := fs.String("recipe-kind", "", "file_edit | file_write | shell_recipe (for --type recipe)")
		title := fs.String("title", "", "pattern, recipe, or note title")
		trigger := fs.String("trigger", "", "comma-separated plain-English keywords")
		cmdStr := fs.String("cmd", "", "shell command to learn or avoid")
		filePath := fs.String("file", "", "workspace-relative file path (for --type recipe)")
		oldSnippet := fs.String("old", "", "exact old snippet replaced (for --type recipe)")
		newSnippet := fs.String("new", "", "exact new snippet written (for --type recipe)")
		verifyCmd := fs.String("verify", "", "verification command (for --type recipe)")
		whyNote := fs.String("why", "", "short 1-line technical rationale (max 140 chars)")
		fixesErr := fs.String("fixes-error", "", "optional specific error signature this pattern fixes")
		errSig := fs.String("error", "", "optional error signature for avoid rule or recipe")
		reason := fs.String("reason", "", "explanation or note body")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		var triggers []string
		for _, part := range strings.Split(*trigger, ",") {
			if p := strings.TrimSpace(part); p != "" {
				triggers = append(triggers, p)
			}
		}
		source := "ai_recorded"
		normKind := strings.ToLower(strings.TrimSpace(*kind))
		if normKind == "dont" || normKind == "don't" || normKind == "avoid" || len(triggers) > 0 {
			source = "manual"
		}
		return postCtlJSON(baseURL+"/api/bridge/swarm/learn", token, map[string]any{
			"kind":                *kind,
			"recipeKind":          *recipeKind,
			"title":               *title,
			"triggers":            triggers,
			"command":             *cmdStr,
			"filePath":            *filePath,
			"oldSnippet":          *oldSnippet,
			"newSnippet":          *newSnippet,
			"verifyCommand":       *verifyCmd,
			"whyNote":             *whyNote,
			"fixesErrorSignature": *fixesErr,
			"errorSignature":      *errSig,
			"reason":              *reason,
			"source":              source,
		})
	case "cloud-status":
		respBody, code := doCtlHTTP("GET", baseURL+"/api/bridge/cloud/status", token, nil)
		fmt.Println(respBody)
		return code
	case "cloud-push":
		fs := flag.NewFlagSet("cloud-push", flag.ContinueOnError)
		dir := fs.String("dir", "", "optional workspace directory to push")
		msg := fs.String("msg", "", "commit message")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		respBody, code := doCtlHTTPTimeout("POST", baseURL+"/api/bridge/cloud/push", token, map[string]any{
			"dir":     strings.TrimSpace(*dir),
			"message": strings.TrimSpace(*msg),
		}, 120*time.Second)
		fmt.Println(respBody)
		return code
	case "cloud-dispatch":
		fs := flag.NewFlagSet("cloud-dispatch", flag.ContinueOnError)
		workflow := fs.String("workflow", "", "workflow filename (e.g. build.yml); leave empty to auto-detect")
		ref := fs.String("ref", "main", "git ref (default main)")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		respBody, code := doCtlHTTPTimeout("POST", baseURL+"/api/bridge/cloud/dispatch", token, map[string]any{
			"workflow": strings.TrimSpace(*workflow),
			"ref":      strings.TrimSpace(*ref),
		}, 30*time.Second)
		fmt.Println(respBody)
		return code
	case "cloud-runs":
		fs := flag.NewFlagSet("cloud-runs", flag.ContinueOnError)
		limit := fs.Int("limit", 8, "max workflow runs to list")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		respBody, code := doCtlHTTPTimeout("GET", baseURL+"/api/bridge/cloud/runs?limit="+strconv.Itoa(*limit), token, nil, 30*time.Second)
		fmt.Println(respBody)
		return code
	case "cloud-pull":
		fs := flag.NewFlagSet("cloud-pull", flag.ContinueOnError)
		runID := fs.Int64("run-id", 0, "optional workflow run id (0 = latest completed)")
		dir := fs.String("dir", "", "optional local target directory for pulled source")
		autoClean := fs.Bool("auto-clean", false, "clean cloud repo contents & runs immediately after pulling locally")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		respBody, code := doCtlHTTPTimeout("POST", baseURL+"/api/bridge/cloud/pull", token, map[string]any{
			"runId":     *runID,
			"sourceDir": strings.TrimSpace(*dir),
			"autoClean": *autoClean,
		}, 180*time.Second)
		fmt.Println(respBody)
		return code
	case "cloud-clean":
		fs := flag.NewFlagSet("cloud-clean", flag.ContinueOnError)
		pullFirst := fs.Bool("pull-first", false, "download source + latest build artifacts locally before wiping cloud repo")
		dir := fs.String("dir", "", "optional local target directory when --pull-first is set")
		if err := fs.Parse(subArgs); err != nil {
			return 2
		}
		respBody, code := doCtlHTTPTimeout("POST", baseURL+"/api/bridge/cloud/clean", token, map[string]any{
			"pullFirst": *pullFirst,
			"sourceDir": strings.TrimSpace(*dir),
		}, 180*time.Second)
		fmt.Println(respBody)
		return code
	default:
		fmt.Fprintf(os.Stderr, "ocodex-ctl: unknown subcommand %q\n", sub)
		printCtlUsage()
		return 2
	}
}

func printSwarmSummary(rawJSON string) {
	var parsed struct {
		Swarm struct {
			WorkerCount       int  `json:"workerCount"`
			MaxSafeWorkers    int  `json:"maxSafeWorkers"`
			DeviceRamMb       int  `json:"deviceRamMb"`
			RamGuardActive    bool `json:"ramGuardActive"`
			AutoLearnEnabled  bool `json:"autoLearnEnabled"`
			AutoRecoverBgJobs bool `json:"autoRecoverBgJobs"`
			StateSizeBytes    int  `json:"stateSizeBytes"`
			Workers           []struct {
				Name             string `json:"name"`
				Status           string `json:"status"`
				CurrentTaskTitle string `json:"currentTaskTitle"`
				CompletedCount   int    `json:"completedCount"`
				FailedCount      int    `json:"failedCount"`
			} `json:"workers"`
			Tasks []struct {
				ID             string `json:"id"`
				Title          string `json:"title"`
				Status         string `json:"status"`
				WinningCommand string `json:"winningCommand"`
				FinalNote      string `json:"finalNote"`
				Attempts       []any  `json:"attempts"`
			} `json:"tasks"`
			Playbook   []any `json:"playbook"`
			Recipes    []any `json:"recipes"`
			AvoidRules []any `json:"avoidRules"`
			Notes      []any `json:"notes"`
			Metrics    struct {
				TotalTasksCompleted     int `json:"totalTasksCompleted"`
				TotalAutoRecoveries     int `json:"totalAutoRecoveries"`
				TotalDeadEnds           int `json:"totalDeadEnds"`
				BackgroundJobsWatched   int `json:"backgroundJobsWatched"`
				BackgroundJobsAutoFixed int `json:"backgroundJobsAutoFixed"`
				EstimatedAiCallsSaved   int `json:"estimatedAiCallsSaved"`
			} `json:"metrics"`
		} `json:"swarm"`
	}
	if err := json.Unmarshal([]byte(rawJSON), &parsed); err != nil {
		fmt.Println(rawJSON)
		return
	}
	s := parsed.Swarm
	fmt.Printf("Agent Swarm: %d/%d safe bots | RAM=%dMB guard=%v | memory=%.1f/256 KB | learn=%v bg_recover=%v\n",
		s.WorkerCount, s.MaxSafeWorkers, s.DeviceRamMb, s.RamGuardActive,
		float64(s.StateSizeBytes)/1024.0, s.AutoLearnEnabled, s.AutoRecoverBgJobs)
	fmt.Printf("Counts: playbook=%d recipes=%d avoid=%d notes=%d | done=%d recovered=%d dead_ends=%d bg_watched=%d bg_fixed=%d saved_ai_calls=%d\n",
		len(s.Playbook), len(s.Recipes), len(s.AvoidRules), len(s.Notes),
		s.Metrics.TotalTasksCompleted, s.Metrics.TotalAutoRecoveries, s.Metrics.TotalDeadEnds,
		s.Metrics.BackgroundJobsWatched, s.Metrics.BackgroundJobsAutoFixed, s.Metrics.EstimatedAiCallsSaved)
	for _, w := range s.Workers {
		line := fmt.Sprintf("  - %s [%s] done=%d fail=%d", w.Name, w.Status, w.CompletedCount, w.FailedCount)
		if w.CurrentTaskTitle != "" {
			line += fmt.Sprintf(" task=%q", w.CurrentTaskTitle)
		}
		fmt.Println(line)
	}
	if len(s.Tasks) > 0 {
		fmt.Println("Recent tasks:")
		limit := len(s.Tasks)
		if limit > 6 {
			limit = 6
		}
		for i := 0; i < limit; i++ {
			t := s.Tasks[i]
			fmt.Printf("  - %s [%s] %q (attempts=%d): %s\n", t.ID, t.Status, t.Title, len(t.Attempts), t.FinalNote)
		}
	}
}

func printCtlUsage() {
	fmt.Println(`ocodex-ctl — OpencodeX app control, Agent Clock, background jobs, Agent Swarm & Cloud Workspace CLI
Usage:
  ocodex-ctl close          --reason "Task finished" [--mode full|minimize]
  ocodex-ctl clock          --delay 10 --prompt "Check CI build" [--label "CI"] [--mode deep_sleep|light_sleep] [--session same_session|new_session] [--session-title "Nightly Audit"]
  ocodex-ctl job-start      --cmd "make test" [--wake-prompt "Inspect test output"] [--label "Tests"] [--session same_session|new_session] [--session-title "Test Run"]
  ocodex-ctl job-list
  ocodex-ctl job-kill       --id <job_id>
  ocodex-ctl swarm-add      --title "Run tests" --goal "run project tests" [--cmd "pytest -q"] [--alt "python -m pytest"] [--verify "test -f report.xml"] [--retries 5] [--wake-on-complete]
  ocodex-ctl swarm-status   [--summary]
  ocodex-ctl swarm-search   --query "gradle test" [--limit 6]
  ocodex-ctl swarm-learn    --type do|dont|recipe|note --title "..." [--trigger "test,build"] [--cmd "..."] [--file "..."] [--old "..."] [--new "..."] [--verify "..."] [--why "..."] [--fixes-error "missing_dependency"] [--reason "..."]
  ocodex-ctl cloud-status
  ocodex-ctl cloud-push     [--dir "."] [--msg "Build app"]
  ocodex-ctl cloud-dispatch [--workflow build.yml] [--ref main]
  ocodex-ctl cloud-runs     [--limit 8]
  ocodex-ctl cloud-pull     [--run-id 0] [--dir ""] [--auto-clean]
  ocodex-ctl cloud-clean    [--pull-first] [--dir ""]`)
}

func postCtlJSON(url, token string, body map[string]any) int {
	respBody, code := doCtlHTTP("POST", url, token, body)
	fmt.Println(respBody)
	return code
}

func doCtlHTTP(method, url, token string, body map[string]any) (string, int) {
	return doCtlHTTPTimeout(method, url, token, body, 10*time.Second)
}

func doCtlHTTPTimeout(method, url, token string, body map[string]any, timeout time.Duration) (string, int) {
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return fmt.Sprintf(`{"error":%q}`, err.Error()), 1
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, url, reader)
	if err != nil {
		return fmt.Sprintf(`{"error":%q}`, err.Error()), 1
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	client := &http.Client{Timeout: timeout}
	resp, err := client.Do(req)
	if err != nil {
		return fmt.Sprintf(`{"error":%q}`, err.Error()), 1
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return string(data), 1
	}
	return string(data), 0
}
