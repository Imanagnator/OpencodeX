package cloudws

import (
	"fmt"
	"regexp"
	"strings"
)

var (
	// Matches github.com/<owner>/<repo>, api.github.com/repos/<owner>/<repo>,
	// and git@github.com:<owner>/<repo> in shell commands or remote URLs.
	githubHTTPSRepoRe = regexp.MustCompile(`(?i)(?:https?://)?(?:www\.)?github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)`)
	githubAPIRepoRe   = regexp.MustCompile(`(?i)api\.github\.com/repos/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)`)
	githubSSHRepoRe   = regexp.MustCompile(`(?i)git@github\.com:([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)`)
	shellSegmentSplit = regexp.MustCompile(`\s*(?:&&|\|\||;|\||\n)\s*`)
)

// CheckCommand enforces GitHub Workspace mode rules on any shell command
// executed by AI agents (HandleExec, ControlHub background jobs, Swarm bots,
// and BYOAK harness toolBash).
//
// Returns "" when allowed, or a plain-English refusal explaining how to use
// GitHub Actions workflow automation on the locked repository.
func (m *Manager) CheckCommand(cmdStr string) string {
	m.mu.Lock()
	active := m.executionMode == ModeGitHub && m.connected && m.repoLocked && m.lockedOwner != "" && m.lockedRepo != ""
	lockedOwner := m.lockedOwner
	lockedRepo := m.lockedRepo
	m.mu.Unlock()

	if !active {
		return ""
	}
	trimmed := strings.TrimSpace(cmdStr)
	if trimmed == "" {
		return ""
	}
	lockedFull := lockedOwner + "/" + lockedRepo

	// 1. Strict Repo Isolation Lock: reject any shell command referencing
	//    another GitHub repository or attempting account-wide GitHub CLI ops.
	if msg := checkGitHubRepoReferences(trimmed, lockedOwner, lockedRepo); msg != "" {
		return msg
	}

	// 2. Local Build & App-Creation Lock: when GitHub Workspace mode is active,
	//    AI must not create/scaffold apps or compile locally — it must push to
	//    the locked repo and compile via GitHub Actions workflows.
	if tool := detectLocalBuildOrCreate(trimmed); tool != "" {
		return fmt.Sprintf(
			"Blocked by GitHub Workspace mode: local build/app creation (%s) is disabled while connected to GitHub Workspace (%s). "+
				"Write your source files and .github/workflows/*.yml, then use GitHub Actions workflow automation (`github_push` / `ocodex-ctl github-push`, `github_dispatch`, `github_runs`, `github_pull`) to compile on GitHub.",
			tool, lockedFull,
		)
	}
	return ""
}

// CheckGitRemoteURL enforces the strict repo lock on direct git panel actions
// (clone/push/pull) while GitHub Workspace mode is active.
func (m *Manager) CheckGitRemoteURL(remoteURL string) string {
	m.mu.Lock()
	active := m.executionMode == ModeGitHub && m.connected && m.repoLocked && m.lockedOwner != "" && m.lockedRepo != ""
	lockedOwner := m.lockedOwner
	lockedRepo := m.lockedRepo
	m.mu.Unlock()

	if !active || strings.TrimSpace(remoteURL) == "" {
		return ""
	}
	return checkGitHubRepoReferences(remoteURL, lockedOwner, lockedRepo)
}

func checkGitHubRepoReferences(text, lockedOwner, lockedRepo string) string {
	lockedFull := lockedOwner + "/" + lockedRepo

	checkMatches := func(matches [][]string) string {
		for _, m := range matches {
			if len(m) < 3 {
				continue
			}
			owner := strings.TrimSpace(m[1])
			repo := strings.TrimSuffix(strings.TrimSpace(m[2]), ".git")
			if owner == "" || repo == "" {
				continue
			}
			// Ignore non-repo github.com top-level paths (e.g. github.com/features/actions)
			lowOwner := strings.ToLower(owner)
			if lowOwner == "features" || lowOwner == "topics" || lowOwner == "settings" || lowOwner == "orgs" || lowOwner == "marketplace" {
				continue
			}
			if !strings.EqualFold(owner, lockedOwner) || !strings.EqualFold(repo, lockedRepo) {
				return fmt.Sprintf(
					"Blocked by GitHub Repo Lock: GitHub Workspace is locked to %s — AI agents cannot access %s/%s.",
					lockedFull, owner, repo,
				)
			}
		}
		return ""
	}

	if msg := checkMatches(githubHTTPSRepoRe.FindAllStringSubmatch(text, -1)); msg != "" {
		return msg
	}
	if msg := checkMatches(githubAPIRepoRe.FindAllStringSubmatch(text, -1)); msg != "" {
		return msg
	}
	if msg := checkMatches(githubSSHRepoRe.FindAllStringSubmatch(text, -1)); msg != "" {
		return msg
	}

	// Block GitHub CLI (`gh`) commands that mutate/access arbitrary repos or auth.
	for _, seg := range shellSegmentSplit.Split(text, -1) {
		tokens := tokenizeCommand(seg)
		if len(tokens) == 0 {
			continue
		}
		bin := baseCommandName(tokens[0])
		if bin == "gh" {
			if len(tokens) >= 2 {
				sub := strings.ToLower(tokens[1])
				if sub == "repo" || sub == "auth" || sub == "api" || sub == "pr" || sub == "issue" || sub == "release" {
					return fmt.Sprintf(
						"Blocked by GitHub Repo Lock: `gh %s` is disabled while locked to %s. Use `ocodex-ctl github-*` or the locked proxy.",
						sub, lockedFull,
					)
				}
			}
		}
	}
	return ""
}

func detectLocalBuildOrCreate(cmdStr string) string {
	for _, seg := range shellSegmentSplit.Split(cmdStr, -1) {
		tokens := tokenizeCommand(seg)
		if len(tokens) == 0 {
			continue
		}
		// Skip leading env assignments (`FOO=bar`), `env`, `time`, `nice`, `nohup`.
		idx := 0
		for idx < len(tokens) {
			t := tokens[idx]
			if strings.Contains(t, "=") && !strings.HasPrefix(t, "-") {
				idx++
				continue
			}
			b := baseCommandName(t)
			if b == "env" || b == "time" || b == "nice" || b == "nohup" {
				idx++
				continue
			}
			break
		}
		if idx >= len(tokens) {
			continue
		}
		args := tokens[idx:]
		bin := baseCommandName(args[0])

		// Always allow our own bridge control CLI (ocodex-ctl github-push, swarm-*, etc.)
		if bin == "ocodex-ctl" {
			continue
		}
		// Allow harmless version/help probes (e.g. `go version`, `gradle --version`).
		if isPureVersionOrHelpProbe(args) {
			continue
		}

		sub := ""
		if len(args) > 1 {
			sub = strings.ToLower(args[1])
		}
		sub2 := ""
		if len(args) > 2 {
			sub2 = strings.ToLower(args[2])
		}

		switch bin {
		case "gradle", "gradlew", "gradlew.bat":
			return bin
		case "mvn", "mvnw", "javac", "kotlinc", "kotlinc-jvm", "aapt", "aapt2", "d8", "r8", "apksigner":
			return bin
		case "gcc", "g++", "cc", "c++", "clang", "clang++", "rustc", "ld", "cmake", "ninja", "make", "gmake", "meson", "bazel", "buck":
			return bin
		case "pyinstaller", "cxfreeze", "nuitka", "maturin":
			return bin
		case "go":
			switch sub {
			case "build", "install", "run", "test", "generate":
				return "go " + sub
			case "mod":
				if sub2 == "init" {
					return "go mod init"
				}
			}
		case "cargo":
			switch sub {
			case "build", "run", "test", "check", "new", "init", "install", "package", "clippy":
				return "cargo " + sub
			}
		case "flutter":
			switch sub {
			case "build", "create", "run", "test", "pub":
				return "flutter " + sub
			}
		case "dart":
			if sub == "compile" || sub == "create" || sub == "run" || sub == "test" {
				return "dart " + sub
			}
		case "dotnet":
			if sub == "build" || sub == "new" || sub == "publish" || sub == "run" || sub == "test" {
				return "dotnet " + sub
			}
		case "zig":
			if sub == "build" || sub == "build-exe" || sub == "build-lib" || sub == "init" {
				return "zig " + sub
			}
		case "npm", "pnpm", "yarn", "bun":
			switch sub {
			case "create", "init", "build", "compile", "bundle", "dev", "start":
				return bin + " " + sub
			case "run":
				if isBuildOrScaffoldScript(sub2) {
					return bin + " run " + sub2
				}
			}
		case "npx", "pnpx", "bunx":
			if strings.HasPrefix(sub, "create-") || sub == "vite" || sub == "next" || sub == "expo" || sub == "react-native" || sub == "tsc" || sub == "webpack" || sub == "esbuild" || sub == "rollup" {
				return bin + " " + sub
			}
		case "tsc", "webpack", "esbuild", "rollup", "parcel", "vite", "next", "expo", "react-native":
			return bin
		case "django-admin":
			if sub == "startproject" || sub == "startapp" {
				return "django-admin " + sub
			}
		case "poetry":
			if sub == "build" || sub == "new" || sub == "init" {
				return "poetry " + sub
			}
		}
	}
	return ""
}

func isBuildOrScaffoldScript(script string) bool {
	s := strings.ToLower(strings.TrimSpace(script))
	if s == "" {
		return false
	}
	for _, kw := range []string{"build", "compile", "bundle", "assemble", "dist", "apk", "release", "android", "ios", "dev", "start", "package"} {
		if s == kw || strings.Contains(s, kw) {
			return true
		}
	}
	return false
}

func isPureVersionOrHelpProbe(args []string) bool {
	if len(args) != 2 {
		return false
	}
	a := strings.ToLower(args[1])
	return a == "--version" || a == "-v" || a == "-version" || a == "version" || a == "--help" || a == "-h"
}

func baseCommandName(raw string) string {
	s := strings.Trim(strings.TrimSpace(raw), `"'`)
	if idx := strings.LastIndex(s, "/"); idx >= 0 {
		s = s[idx+1:]
	}
	return strings.ToLower(s)
}

func tokenizeCommand(seg string) []string {
	fields := strings.Fields(seg)
	out := make([]string, 0, len(fields))
	for _, f := range fields {
		t := strings.Trim(f, `"'`)
		if t != "" {
			out = append(out, t)
		}
	}
	return out
}
