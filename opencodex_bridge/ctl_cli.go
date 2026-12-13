package main

import (
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"os"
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
	default:
		fmt.Fprintf(os.Stderr, "ocodex-ctl: unknown subcommand %q\n", sub)
		printCtlUsage()
		return 2
	}
}

func printCtlUsage() {
	fmt.Println(`ocodex-ctl — OpencodeX app control, Agent Clock & background job CLI
Usage:
  ocodex-ctl close     --reason "Task finished" [--mode full|minimize]
  ocodex-ctl clock     --delay 10 --prompt "Check CI build" [--label "CI"] [--mode deep_sleep|light_sleep] [--session same_session|new_session] [--session-title "Nightly Audit"]
  ocodex-ctl job-start --cmd "make test" [--wake-prompt "Inspect test output"] [--label "Tests"] [--session same_session|new_session] [--session-title "Test Run"]
  ocodex-ctl job-list
  ocodex-ctl job-kill  --id <job_id>`)
}

func postCtlJSON(url, token string, body map[string]any) int {
	respBody, code := doCtlHTTP("POST", url, token, body)
	fmt.Println(respBody)
	return code
}

func doCtlHTTP(method, url, token string, body map[string]any) (string, int) {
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
	client := &http.Client{Timeout: 10 * time.Second}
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
