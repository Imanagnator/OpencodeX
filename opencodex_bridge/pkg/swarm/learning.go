package swarm

import (
	"fmt"
	"regexp"
	"sort"
	"strings"
)

var (
	secretBearerRe = regexp.MustCompile(`(?i)(authorization\s*[:=]\s*bearer\s+)[^\s"']+`)
	secretTokenRe  = regexp.MustCompile(`\b(sk-[A-Za-z0-9_\-]{12,}|ghp_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{16,}|AIza[0-9A-Za-z_\-]{20,}|xox[baprs]-[A-Za-z0-9\-]{12,}|glpat-[A-Za-z0-9_\-]{12,})\b`)
	secretParamRe  = regexp.MustCompile(`(?i)((?:api[_-]?key|token|secret|password)\s*[:=]\s*["']?)[^\s"'&;]{8,}`)
	tokenSplitRe   = regexp.MustCompile(`[^a-z0-9_./+-]+`)
	execScriptRe   = regexp.MustCompile(`^\./([^\s;&|]+)`)
)

var stopWords = map[string]struct{}{
	"the": {}, "and": {}, "for": {}, "with": {}, "this": {}, "that": {}, "from": {},
	"into": {}, "your": {}, "our": {}, "please": {}, "can": {}, "you": {}, "will": {},
	"all": {}, "are": {}, "was": {}, "were": {}, "have": {}, "has": {}, "had": {},
	"run": {}, "do": {}, "make": {}, "get": {}, "set": {}, "use": {}, "let": {},
	"now": {}, "just": {}, "then": {}, "when": {}, "after": {}, "before": {},
}

// ScrubSecrets redacts common API keys, bearer tokens, and passwords so
// sensitive credentials are never persisted into the Swarm Playbook or Notes.
func ScrubSecrets(input string) string {
	if input == "" {
		return ""
	}
	s := secretBearerRe.ReplaceAllString(input, "${1}[REDACTED]")
	s = secretTokenRe.ReplaceAllString(s, "[REDACTED_TOKEN]")
	s = secretParamRe.ReplaceAllString(s, "${1}[REDACTED]")
	return s
}

// IsUnsafeToAutoLearn blocks destructive or meaningless commands from being
// automatically saved into the Playbook.
func IsUnsafeToAutoLearn(cmd string) bool {
	c := strings.TrimSpace(cmd)
	if len(c) < 3 || len(c) > 600 {
		return true
	}
	low := strings.ToLower(c)
	// Never learn bare navigation or trivial echo-only commands unless explicitly taught
	if low == "ls" || low == "pwd" || low == "clear" || low == "exit" || strings.HasPrefix(low, "cd ") {
		return true
	}
	dangerous := []string{
		"rm -rf /",
		"rm -rf ~",
		"rm -rf *",
		"mkfs",
		":(){",
		"dd if=",
		"shutdown",
		"reboot",
		"> /dev/sd",
	}
	for _, bad := range dangerous {
		if strings.Contains(low, bad) {
			return true
		}
	}
	// Do not auto-learn commands containing raw secrets even if partially obfuscated
	if secretTokenRe.MatchString(c) {
		return true
	}
	return false
}

// NormalizeCommand produces a canonical comparison key for deduplicating
// commands and matching Do-Not-Do avoid rules.
func NormalizeCommand(cmd string) string {
	fields := strings.Fields(strings.TrimSpace(cmd))
	return strings.Join(fields, " ")
}

// ExtractKeywords converts plain-English goals or command descriptions into
// clean lowercase search triggers for zero-cost Playbook matching.
func ExtractKeywords(text string) []string {
	low := strings.ToLower(ScrubSecrets(text))
	parts := tokenSplitRe.Split(low, -1)
	seen := make(map[string]struct{}, len(parts))
	out := make([]string, 0, 12)
	for _, p := range parts {
		p = strings.Trim(p, "._-/+")
		if len(p) < 2 {
			continue
		}
		if _, skip := stopWords[p]; skip {
			continue
		}
		if _, dup := seen[p]; dup {
			continue
		}
		seen[p] = struct{}{}
		out = append(out, p)
		if len(out) >= 16 {
			break
		}
	}
	return out
}

// ClassifyErrorSignature inspects an exit code and command output tail to
// produce a stable machine-matchable error signature for auto-recovery and
// Error-to-Fix learning.
func ClassifyErrorSignature(exitCode int, output string) string {
	if exitCode == 0 {
		return ""
	}
	low := strings.ToLower(output)
	switch {
	case exitCode == 124 || strings.Contains(low, "deadline exceeded") || strings.Contains(low, "timed out"):
		return "timeout"
	case exitCode == 127 || strings.Contains(low, "command not found") || strings.Contains(low, "not found in $path"):
		return "command_not_found"
	case exitCode == 126 || strings.Contains(low, "permission denied"):
		return "permission_denied"
	case strings.Contains(low, "could not resolve host") || strings.Contains(low, "connection refused") ||
		strings.Contains(low, "network is unreachable") || strings.Contains(low, "temporary failure in name resolution") ||
		strings.Contains(low, "econnreset") || strings.Contains(low, "tls handshake timeout"):
		return "network_error"
	case strings.Contains(low, "address already in use") || strings.Contains(low, "eaddrinuse"):
		return "port_in_use"
	case strings.Contains(low, "index.lock") || strings.Contains(low, "resource temporarily unavailable") ||
		strings.Contains(low, "lock file") || strings.Contains(low, "already locked"):
		return "lock_busy"
	case strings.Contains(low, "no module named") || strings.Contains(low, "cannot find module") ||
		strings.Contains(low, "missing go.sum entry") || strings.Contains(low, "could not find package") ||
		strings.Contains(low, "modulenotfounderror"):
		return "missing_dependency"
	case strings.Contains(low, "merge conflict") || strings.Contains(low, "non-fast-forward") ||
		strings.Contains(low, "divergent branches"):
		return "git_divergence"
	case strings.Contains(low, "no such file or directory") || strings.Contains(low, "enoent"):
		return "file_not_found"
	case strings.Contains(low, "syntax error") || strings.Contains(low, "syntaxerror") ||
		strings.Contains(low, "compilation failed") || strings.Contains(low, "build failed") ||
		strings.Contains(low, "unresolved reference"):
		return "build_or_syntax_error"
	default:
		return fmt.Sprintf("exit_%d", exitCode)
	}
}

// IsAvoided returns the matching AvoidRule if a command is currently blocked as
// a known Do-Not-Do anti-pattern.
func IsAvoided(cmd string, rules []AvoidRule) *AvoidRule {
	norm := strings.ToLower(NormalizeCommand(cmd))
	if norm == "" {
		return nil
	}
	for i := range rules {
		r := rules[i]
		pat := strings.ToLower(NormalizeCommand(r.CommandPattern))
		if pat == "" {
			continue
		}
		// Manual rules take effect immediately (failCount >= 0); auto-learned
		// avoid rules block once a command has failed at least twice.
		if r.Source != "manual" && r.FailCount < 2 {
			continue
		}
		if norm == pat || strings.HasPrefix(norm, pat+" ") {
			cp := r
			return &cp
		}
	}
	return nil
}

type scoredPattern struct {
	pattern PlaybookPattern
	score   float64
}

// MatchPlaybook ranks learned Playbook patterns against a plain-English goal
// using keyword overlap + reliability weighting, filtering out AvoidRules.
func MatchPlaybook(goal string, playbook []PlaybookPattern, avoidRules []AvoidRule, limit int) []PlaybookPattern {
	goalTokens := ExtractKeywords(goal)
	if len(goalTokens) == 0 || len(playbook) == 0 {
		return nil
	}
	goalSet := make(map[string]struct{}, len(goalTokens))
	for _, t := range goalTokens {
		goalSet[t] = struct{}{}
	}

	scored := make([]scoredPattern, 0, len(playbook))
	for _, p := range playbook {
		if len(p.Commands) == 0 {
			continue
		}
		// Skip patterns whose primary command is explicitly avoided
		if IsAvoided(p.Commands[0], avoidRules) != nil {
			continue
		}
		patTokens := make(map[string]struct{})
		for _, trig := range p.Triggers {
			for _, tk := range ExtractKeywords(trig) {
				patTokens[tk] = struct{}{}
			}
		}
		for _, tk := range ExtractKeywords(p.Title) {
			patTokens[tk] = struct{}{}
		}
		if len(patTokens) == 0 {
			continue
		}

		overlap := 0
		for tk := range goalSet {
			if _, ok := patTokens[tk]; ok {
				overlap++
			}
		}
		if overlap == 0 {
			continue
		}
		union := len(goalSet) + len(patTokens) - overlap
		jaccard := float64(overlap) / float64(union)
		coverage := float64(overlap) / float64(len(goalSet))
		reliability := float64(p.SuccessCount+1) / float64(p.SuccessCount+p.FailCount+2)
		score := (0.55*coverage + 0.45*jaccard) * (0.5 + 0.5*reliability)
		if score >= 0.18 {
			scored = append(scored, scoredPattern{pattern: p, score: score})
		}
	}

	sort.Slice(scored, func(i, j int) bool {
		if scored[i].score != scored[j].score {
			return scored[i].score > scored[j].score
		}
		return scored[i].pattern.SuccessCount > scored[j].pattern.SuccessCount
	})

	if limit <= 0 || limit > len(scored) {
		limit = len(scored)
	}
	out := make([]PlaybookPattern, 0, limit)
	for i := 0; i < limit; i++ {
		out = append(out, scored[i].pattern)
	}
	return out
}

// SuggestAdjustments generates real, safe follow-up commands after a failure:
// first from learned Error-to-Fix Playbook rules matching errSig, then from
// safe deterministic shell recoveries (e.g., chmod +x on EACCES, go mod tidy
// on missing go.sum, backoff retry on transient network/timeout errors).
func SuggestAdjustments(
	failedCmd string,
	errSig string,
	output string,
	playbook []PlaybookPattern,
	avoidRules []AvoidRule,
	alreadyTried map[string]bool,
) []candidateStep {
	var out []candidateStep
	addUnique := func(cmd, strategy, note string) {
		norm := NormalizeCommand(cmd)
		if norm == "" || alreadyTried[norm] {
			return
		}
		if IsAvoided(norm, avoidRules) != nil {
			return
		}
		out = append(out, candidateStep{
			Command:  norm,
			Strategy: strategy,
			Note:     note,
		})
	}

	// 1. Learned Error-to-Fix Playbook entries matching this exact error signature
	if errSig != "" {
		var fixes []PlaybookPattern
		for _, p := range playbook {
			if strings.EqualFold(strings.TrimSpace(p.FixesErrorSignature), errSig) && len(p.Commands) > 0 {
				fixes = append(fixes, p)
			}
		}
		sort.Slice(fixes, func(i, j int) bool {
			return fixes[i].SuccessCount > fixes[j].SuccessCount
		})
		for _, fx := range fixes {
			addUnique(
				strings.Join(fx.Commands, " && "),
				"error_fix",
				fmt.Sprintf("Applied learned fix %q for %s (succeeded %dx before)", fx.Title, errSig, fx.SuccessCount),
			)
		}
	}

	// 2. Deterministic safe local adjustments based on classified failure mode
	lowOut := strings.ToLower(output)
	normFailed := NormalizeCommand(failedCmd)
	switch errSig {
	case "permission_denied":
		if m := execScriptRe.FindStringSubmatch(normFailed); len(m) == 2 {
			script := m[1]
			addUnique(
				fmt.Sprintf("chmod +x ./%s && %s", script, normFailed),
				"auto_adjust",
				fmt.Sprintf("Detected permission denied on ./%s; added execute bit and retrying", script),
			)
		}
	case "missing_dependency":
		if strings.Contains(lowOut, "missing go.sum") || strings.Contains(lowOut, "go mod tidy") {
			addUnique(
				"go mod tidy && "+normFailed,
				"auto_adjust",
				"Detected missing Go module sum; running go mod tidy before retrying",
			)
		}
	case "git_divergence":
		if strings.HasPrefix(strings.ToLower(normFailed), "git pull") {
			addUnique(
				"git fetch --prune && git pull --rebase",
				"auto_adjust",
				"Detected git branch divergence; retrying with fetch --prune and pull --rebase",
			)
		}
	case "network_error", "timeout":
		// One backoff retry for transient network glitches
		retryCmd := "sleep 2 && " + normFailed
		addUnique(
			retryCmd,
			"auto_adjust",
			fmt.Sprintf("Transient %s detected; waiting 2s and retrying once", errSig),
		)
	}
	return out
}

type candidateStep struct {
	Command  string
	Strategy string
	Note     string
}
