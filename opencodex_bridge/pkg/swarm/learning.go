package swarm

import (
	"bufio"
	"fmt"
	"os"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

var (
	secretBearerRe = regexp.MustCompile(`(?i)(authorization\s*[:=]\s*bearer\s+)[^\s"']+`)
	secretTokenRe  = regexp.MustCompile(`\b(sk-[A-Za-z0-9_\-]{12,}|ghp_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{16,}|AIza[0-9A-Za-z_\-]{20,}|xox[baprs]-[A-Za-z0-9\-]{12,}|glpat-[A-Za-z0-9_\-]{12,})\b`)
	secretParamRe  = regexp.MustCompile(`(?i)((?:api[_-]?key|token|secret|password)\s*[:=]\s*["']?)[^\s"'&;]{8,}`)
	tokenSplitRe   = regexp.MustCompile(`[^a-z0-9_./+-]+`)
	execScriptRe   = regexp.MustCompile(`^\./([^\s;&|]+)`)
	fencedShellRe  = regexp.MustCompile("(?s)```(?:bash|sh|shell|zsh)\\s*\\n(.*?)```")
	cmdSplitRe     = regexp.MustCompile(`\s*(?:&&|;)\s*`)
)

var stopWords = map[string]struct{}{
	"the": {}, "and": {}, "for": {}, "with": {}, "this": {}, "that": {}, "from": {},
	"into": {}, "your": {}, "our": {}, "please": {}, "can": {}, "you": {}, "will": {},
	"all": {}, "are": {}, "was": {}, "were": {}, "have": {}, "has": {}, "had": {},
	"run": {}, "do": {}, "make": {}, "get": {}, "set": {}, "use": {}, "let": {},
	"now": {}, "just": {}, "then": {}, "when": {}, "after": {}, "before": {},
}

// synonymGroups maps common developer action verbs and domain terms to a single
// canonical concept token so plain-English instructions ("compile the apk",
// "verify project checks", "repair broken deps") hit Playbook entries reliably
// at $0 AI token cost.
var synonymGroups = map[string][]string{
	"act_build":   {"build", "compile", "assemble", "bundle", "package", "apk", "aab", "gradle", "gradlew", "make", "dist", "binary"},
	"act_test":    {"test", "verify", "check", "validate", "spec", "unit", "pytest", "junit", "jest", "robolectric", "lint", "audit", "assert"},
	"act_fix":     {"fix", "repair", "patch", "heal", "resolve", "debug", "troubleshoot", "recover", "restore", "remediate", "workaround"},
	"act_clean":   {"clean", "clear", "purge", "prune", "wipe", "reset", "flush"},
	"act_install": {"install", "setup", "init", "bootstrap", "deps", "dependency", "dependencies", "package", "packages", "modules", "tidy", "sync", "download", "fetch"},
	"act_push":    {"push", "publish", "upload", "deploy", "release", "ship", "tag"},
	"act_pull":    {"pull", "update", "rebase", "merge", "refresh", "checkout", "clone"},
	"act_status":  {"status", "diff", "changes", "log", "commit", "commits", "history", "branch", "branches"},
	"act_format":  {"format", "fmt", "prettify", "beautify", "style", "gofmt", "ktfmt"},
	"act_start":   {"start", "launch", "serve", "boot", "restart", "reload", "watch", "daemon"},
	"act_stop":    {"stop", "kill", "halt", "terminate", "abort", "cancel"},
	"act_search":  {"search", "find", "grep", "locate", "scan", "inspect"},
}

var tokenToCanonical map[string][]string

func init() {
	tokenToCanonical = make(map[string][]string, 96)
	for canonical, words := range synonymGroups {
		for _, w := range words {
			tokenToCanonical[w] = append(tokenToCanonical[w], canonical)
		}
	}
}

// stemWord performs fast, allocation-light suffix stripping for English dev verbs/nouns
// ("building"->"build", "tests"->"test", "compiled"->"compile", "fixes"->"fix", "verified"->"verify").
func stemWord(w string) string {
	if len(w) <= 3 {
		return w
	}
	switch {
	case strings.HasSuffix(w, "ies") && len(w) > 4:
		return w[:len(w)-3] + "y"
	case strings.HasSuffix(w, "ied") && len(w) > 4:
		return w[:len(w)-3] + "y"
	case strings.HasSuffix(w, "ing") && len(w) > 5:
		base := w[:len(w)-3]
		if _, ok := tokenToCanonical[base+"e"]; ok {
			return base + "e"
		}
		return base
	case strings.HasSuffix(w, "es") && len(w) > 4:
		base := w[:len(w)-2]
		if _, ok := tokenToCanonical[base]; ok {
			return base
		}
		if _, ok := tokenToCanonical[w[:len(w)-1]]; ok {
			return w[:len(w)-1]
		}
	case strings.HasSuffix(w, "ed") && len(w) > 4:
		base := w[:len(w)-2]
		if _, ok := tokenToCanonical[base+"e"]; ok {
			return base + "e"
		}
		return base
	case strings.HasSuffix(w, "s") && !strings.HasSuffix(w, "ss") && len(w) > 3:
		return w[:len(w)-1]
	}
	return w
}

// ExpandSemanticTokens expands exact tokens with stems and canonical action-verb
// synonym groups. Exact terms get weight 1.0; canonical action-group terms get 0.85.
func ExpandSemanticTokens(tokens []string) map[string]float64 {
	weights := make(map[string]float64, len(tokens)*2)
	add := func(k string, w float64) {
		if k == "" {
			return
		}
		if prev, ok := weights[k]; !ok || w > prev {
			weights[k] = w
		}
	}
	for _, raw := range tokens {
		t := strings.ToLower(strings.TrimSpace(raw))
		if len(t) < 2 {
			continue
		}
		add(t, 1.0)
		stem := stemWord(t)
		if stem != t && len(stem) >= 2 {
			add(stem, 0.92)
		}
		for _, c := range tokenToCanonical[t] {
			add(c, 0.85)
		}
		if stem != t {
			for _, c := range tokenToCanonical[stem] {
				add(c, 0.85)
			}
		}
	}
	return weights
}

// MemoryProfile reports live Linux/Android RAM headroom so worker concurrency
// stays safe on 4 GB RAM phones running in Light Sleep.
type MemoryProfile struct {
	TotalMB        int
	AvailableMB    int
	MaxSafeWorkers int
	LowMemoryNow   bool
}

// DetectMemoryProfile reads /proc/meminfo on Linux/Android and computes a safe
// worker-bot cap for the device's physical RAM class:
//   - <= 4.5 GB RAM (4 GB phones): max 2 concurrent bots
//   - <= 6.5 GB RAM (6 GB phones): max 3 concurrent bots
//   - <= 9.5 GB RAM (8 GB phones): max 4 concurrent bots
//   - > 9.5 GB RAM (12+ GB devices): max 6 concurrent bots
// Also flags LowMemoryNow if MemAvailable drops below 450 MB so active bots
// serialize heavy subprocesses instead of triggering Android's LMK OOM killer.
func DetectMemoryProfile() MemoryProfile {
	return parseMemInfoFile("/proc/meminfo")
}

func parseMemInfoFile(path string) MemoryProfile {
	f, err := os.Open(path)
	if err != nil {
		// Non-Linux or restricted procfs: conservative mobile-safe default.
		return MemoryProfile{TotalMB: 0, AvailableMB: 0, MaxSafeWorkers: 2, LowMemoryNow: false}
	}
	defer f.Close()

	var totalKB, availKB int64
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := sc.Text()
		if strings.HasPrefix(line, "MemTotal:") {
			totalKB = parseMemInfoKB(line)
		} else if strings.HasPrefix(line, "MemAvailable:") {
			availKB = parseMemInfoKB(line)
		}
		if totalKB > 0 && availKB > 0 {
			break
		}
	}
	return computeMemoryProfile(int(totalKB/1024), int(availKB/1024))
}

func parseMemInfoKB(line string) int64 {
	fields := strings.Fields(line)
	if len(fields) < 2 {
		return 0
	}
	v, err := strconv.ParseInt(fields[1], 10, 64)
	if err != nil {
		return 0
	}
	return v
}

func computeMemoryProfile(totalMB, availMB int) MemoryProfile {
	maxW := 2
	switch {
	case totalMB <= 0:
		maxW = 2
	case totalMB <= 4608: // 4 GB Android phone class (typically 3600–4096 MB reported)
		maxW = 2
	case totalMB <= 6656: // 6 GB phone class
		maxW = 3
	case totalMB <= 9728: // 8 GB phone class
		maxW = 4
	default:
		maxW = maxWorkerCount
	}
	lowNow := availMB > 0 && availMB < 450
	return MemoryProfile{
		TotalMB:        totalMB,
		AvailableMB:    availMB,
		MaxSafeWorkers: maxW,
		LowMemoryNow:   lowNow,
	}
}

// ScrubSecrets redacts common API keys, bearer tokens, and passwords so
// sensitive credentials are never persisted into the Swarm Playbook, Recipes, or Notes.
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
// automatically saved into the Playbook or Recipes.
func IsUnsafeToAutoLearn(cmd string) bool {
	c := strings.TrimSpace(cmd)
	if len(c) < 3 || len(c) > 600 {
		return true
	}
	low := strings.ToLower(c)
	// Never learn bare navigation or trivial commands unless explicitly taught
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
		"ocodex-ctl ",
	}
	for _, bad := range dangerous {
		if strings.Contains(low, bad) {
			return true
		}
	}
	if secretTokenRe.MatchString(c) {
		return true
	}
	return false
}

// ExtractShellRecipesFromReply extracts ONLY structured, single-line executable
// shell commands from fenced ```bash/sh blocks in an AI reply — never raw
// conversational prose, placeholders, or multi-line prose explanations.
func ExtractShellRecipesFromReply(replyText string) []string {
	if replyText == "" {
		return nil
	}
	matches := fencedShellRe.FindAllStringSubmatch(replyText, 6)
	if len(matches) == 0 {
		return nil
	}
	seen := make(map[string]struct{})
	out := make([]string, 0, 4)
	for _, m := range matches {
		if len(m) < 2 {
			continue
		}
		for _, rawLine := range strings.Split(m[1], "\n") {
			line := strings.TrimSpace(rawLine)
			if line == "" || strings.HasPrefix(line, "#") {
				continue
			}
			// Strip leading "$ " prompt markers
			if strings.HasPrefix(line, "$ ") {
				line = strings.TrimSpace(line[2:])
			}
			// Skip lines containing template placeholders like <your-token> or YOUR_API_KEY
			if strings.Contains(line, "<") && strings.Contains(line, ">") {
				continue
			}
			if strings.Contains(line, "YOUR_") || strings.Contains(line, "REPLACE_ME") {
				continue
			}
			norm := NormalizeCommand(ScrubSecrets(line))
			if norm == "" || len(norm) > 260 || IsUnsafeToAutoLearn(norm) {
				continue
			}
			if _, dup := seen[norm]; dup {
				continue
			}
			seen[norm] = struct{}{}
			out = append(out, norm)
			if len(out) >= 3 {
				return out
			}
		}
	}
	return out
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

// IsGenericErrorSignature returns true for broad catch-all error signatures
// (empty, command_not_found, or raw exit_N) that must NEVER be bound globally
// as automatic Error-to-Fix rules (otherwise an unrelated fix masks real failures).
func IsGenericErrorSignature(errSig string) bool {
	low := strings.ToLower(strings.TrimSpace(errSig))
	if low == "" || low == "command_not_found" {
		return true
	}
	return strings.HasPrefix(low, "exit_")
}

// IsTrivialNoOpCommand returns true when a command only prints text or exits 0
// without writing files or performing real work (e.g., `echo OK`, `printf hi`,
// `true`, `:`, `pwd`). Such commands must never be applied as error_fix
// recoveries so they cannot mask real command failures.
func IsTrivialNoOpCommand(cmd string) bool {
	norm := strings.TrimSpace(cmd)
	if norm == "" {
		return true
	}
	// File redirections or pipes into tee/files perform real workspace side effects.
	if strings.Contains(norm, ">") || strings.Contains(strings.ToLower(norm), "| tee") {
		return false
	}
	parts := cmdSplitRe.Split(norm, -1)
	if len(parts) == 0 {
		return true
	}
	for _, rawPart := range parts {
		p := strings.TrimSpace(rawPart)
		if p == "" {
			continue
		}
		fields := strings.Fields(p)
		if len(fields) == 0 {
			continue
		}
		head := strings.ToLower(fields[0])
		switch head {
		case "echo", "printf", "true", ":", "pwd":
			// trivial print/no-op segment; keep checking remaining segments
		default:
			return false
		}
	}
	return true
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
		// Explicitly taught DO-NOT-DO rules (Immediate or Source=="manual")
		// take effect immediately on strike #1; passive failure observations
		// block once a command has failed at least twice.
		if !r.Immediate && r.Source != "manual" && r.FailCount < 2 {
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

type tokenIndex struct {
	tokens    []string
	exact     map[string]struct{}
	stems     map[string]struct{}
	canonical map[string]struct{}
}

func buildTokenIndex(tokens []string) tokenIndex {
	idx := tokenIndex{
		tokens:    make([]string, 0, len(tokens)),
		exact:     make(map[string]struct{}, len(tokens)),
		stems:     make(map[string]struct{}, len(tokens)),
		canonical: make(map[string]struct{}, len(tokens)),
	}
	seen := make(map[string]struct{}, len(tokens))
	for _, raw := range tokens {
		t := strings.ToLower(strings.TrimSpace(raw))
		if len(t) < 2 {
			continue
		}
		if _, dup := seen[t]; dup {
			continue
		}
		seen[t] = struct{}{}
		idx.tokens = append(idx.tokens, t)
		idx.exact[t] = struct{}{}
		stem := stemWord(t)
		if len(stem) >= 2 {
			idx.stems[stem] = struct{}{}
		}
		for _, c := range tokenToCanonical[t] {
			idx.canonical[c] = struct{}{}
		}
		if stem != t {
			for _, c := range tokenToCanonical[stem] {
				idx.canonical[c] = struct{}{}
			}
		}
	}
	return idx
}

func tokenMatchScore(tok string, target tokenIndex) float64 {
	if _, ok := target.exact[tok]; ok {
		return 1.0
	}
	stem := stemWord(tok)
	if _, ok := target.stems[stem]; ok {
		return 0.92
	}
	for _, c := range tokenToCanonical[tok] {
		if _, ok := target.canonical[c]; ok {
			return 0.85
		}
	}
	if stem != tok {
		for _, c := range tokenToCanonical[stem] {
			if _, ok := target.canonical[c]; ok {
				return 0.85
			}
		}
	}
	return 0
}

// semanticSimilarity scores two token lists by computing per-token best matches
// (exact=1.0, stem=0.92, canonical action-verb synonym=0.85) in both directions
// so multi-synonym plain-English prompts never dilute their own match score.
func semanticSimilarity(goalIdx, candIdx tokenIndex) float64 {
	if len(goalIdx.tokens) == 0 || len(candIdx.tokens) == 0 {
		return 0
	}
	var goalSum float64
	for _, t := range goalIdx.tokens {
		goalSum += tokenMatchScore(t, candIdx)
	}
	if goalSum <= 0 {
		return 0
	}
	var candSum float64
	for _, t := range candIdx.tokens {
		candSum += tokenMatchScore(t, goalIdx)
	}
	goalCov := goalSum / float64(len(goalIdx.tokens))
	candCov := candSum / float64(len(candIdx.tokens))
	return 0.65*goalCov + 0.35*candCov
}

// matchSpecificity counts how many distinct goal tokens matched the candidate
// and whether at least one matched token is a non-generic specific token (i.e.
// an exact/stem match on a word that is NOT solely a generic action verb like
// "test"/"verify"/"build"/"run"). This prevents unrelated multi-word goals such
// as "neg verify fail" from matching a "go test" Playbook on one generic verb.
func matchSpecificity(goalIdx, candIdx tokenIndex) (matchedGoalTokens int, hasSpecificMatch bool) {
	for _, tok := range goalIdx.tokens {
		sc := tokenMatchScore(tok, candIdx)
		if sc <= 0 {
			continue
		}
		matchedGoalTokens++
		isGenericVerb := len(tokenToCanonical[tok]) > 0 || len(tokenToCanonical[stemWord(tok)]) > 0
		if !isGenericVerb && sc >= 0.90 {
			hasSpecificMatch = true
		}
	}
	return matchedGoalTokens, hasSpecificMatch
}

func hasExplicitTriggerMatch(goal string, goalIdx tokenIndex, triggers []string) bool {
	lowGoal := strings.ToLower(strings.TrimSpace(goal))
	if lowGoal == "" || len(triggers) == 0 {
		return false
	}
	for _, raw := range triggers {
		trig := strings.ToLower(strings.TrimSpace(raw))
		if len(trig) < 2 {
			continue
		}
		if _, ok := goalIdx.exact[trig]; ok {
			return true
		}
		if strings.Contains(trig, " ") && strings.Contains(lowGoal, trig) {
			return true
		}
	}
	return false
}

// MatchPlaybook ranks learned Playbook patterns against a plain-English goal
// using synonym/action-verb expansion + reliability weighting, filtering out AvoidRules.
func MatchPlaybook(goal string, playbook []PlaybookPattern, avoidRules []AvoidRule, limit int) []PlaybookPattern {
	goalTokens := ExtractKeywords(goal)
	if len(goalTokens) == 0 || len(playbook) == 0 {
		return nil
	}
	goalIdx := buildTokenIndex(goalTokens)

	scored := make([]scoredPattern, 0, len(playbook))
	for _, p := range playbook {
		if len(p.Commands) == 0 {
			continue
		}
		// Skip patterns whose primary command is explicitly avoided
		if IsAvoided(p.Commands[0], avoidRules) != nil {
			continue
		}
		rawCand := make([]string, 0, len(p.Triggers)+8)
		for _, trig := range p.Triggers {
			if t := strings.ToLower(strings.TrimSpace(trig)); t != "" {
				rawCand = append(rawCand, t)
			}
			rawCand = append(rawCand, ExtractKeywords(trig)...)
		}
		rawCand = append(rawCand, ExtractKeywords(p.Title)...)
		rawCand = append(rawCand, ExtractKeywords(strings.Join(p.Commands, " "))...)
		if len(rawCand) == 0 {
			continue
		}
		candIdx := buildTokenIndex(rawCand)
		sim := semanticSimilarity(goalIdx, candIdx)
		if sim <= 0 {
			continue
		}
		matchedCount, hasSpecific := matchSpecificity(goalIdx, candIdx)
		explicitHit := hasExplicitTriggerMatch(goal, goalIdx, p.Triggers)
		// Reject noisy 1-verb coincidental hits on multi-word goals (e.g.
		// "neg verify fail" matching a "go test" Playbook only via "verify"~"test").
		if len(goalIdx.tokens) >= 2 && matchedCount == 1 && !hasSpecific && !explicitHit {
			continue
		}
		reliability := float64(p.SuccessCount+1) / float64(p.SuccessCount+p.FailCount+2)
		score := sim * (0.5 + 0.5*reliability)
		if explicitHit && score < 0.55 {
			score = 0.55
		}
		if score >= 0.34 {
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

type scoredRecipe struct {
	recipe TechRecipe
	score  float64
}

// MatchTechRecipes finds the most relevant structured Technical Memory recipes
// for a goal or error signature (used to enrich Dead-End Field Reports and to
// execute verified recipes at $0 token cost).
func MatchTechRecipes(goal, errSig string, recipes []TechRecipe, limit int) []TechRecipe {
	if len(recipes) == 0 {
		return nil
	}
	goalIdx := buildTokenIndex(ExtractKeywords(goal))
	scored := make([]scoredRecipe, 0, len(recipes))
	for _, r := range recipes {
		var score float64
		errMatched := false
		if errSig != "" && strings.EqualFold(strings.TrimSpace(r.ErrorSignature), strings.TrimSpace(errSig)) {
			score += 0.9
			errMatched = true
		}
		if len(goalIdx.tokens) > 0 {
			candTokens := make([]string, 0, len(r.Triggers)+12)
			for _, trig := range r.Triggers {
				if t := strings.ToLower(strings.TrimSpace(trig)); t != "" {
					candTokens = append(candTokens, t)
				}
				candTokens = append(candTokens, ExtractKeywords(trig)...)
			}
			candTokens = append(candTokens, ExtractKeywords(r.Title+" "+r.FilePath+" "+r.Command+" "+r.VerifyCommand+" "+r.WhyNote)...)
			candIdx := buildTokenIndex(candTokens)
			sim := semanticSimilarity(goalIdx, candIdx)
			explicitHit := hasExplicitTriggerMatch(goal, goalIdx, r.Triggers)
			matchedCount, hasSpecific := matchSpecificity(goalIdx, candIdx)
			if explicitHit {
				if sim < 0.85 {
					sim = 0.85
				}
				score += sim
			} else if errMatched || !(len(goalIdx.tokens) >= 2 && matchedCount == 1 && !hasSpecific) {
				score += sim
			}
		}
		if score >= 0.34 {
			scored = append(scored, scoredRecipe{recipe: r, score: score})
		}
	}
	sort.Slice(scored, func(i, j int) bool {
		if scored[i].score != scored[j].score {
			return scored[i].score > scored[j].score
		}
		return scored[i].recipe.SuccessCount > scored[j].recipe.SuccessCount
	})
	if limit <= 0 || limit > len(scored) {
		limit = len(scored)
	}
	out := make([]TechRecipe, 0, limit)
	for i := 0; i < limit; i++ {
		out = append(out, scored[i].recipe)
	}
	return out
}

// SearchMemory performs fast, zero-token local search across Playbook patterns,
// Structured Technical Recipes, DO-NOT-DO AvoidRules, and Field Notes using
// synonym-aware semantic scoring plus direct substring matching.
func SearchMemory(
	query string,
	playbook []PlaybookPattern,
	recipes []TechRecipe,
	avoidRules []AvoidRule,
	notes []SwarmNote,
	limit int,
) SwarmSearchResult {
	q := strings.TrimSpace(query)
	if limit <= 0 {
		limit = 6
	}
	if limit > 20 {
		limit = 20
	}
	res := SwarmSearchResult{
		Query:      q,
		Playbook:   []PlaybookPattern{},
		Recipes:    []TechRecipe{},
		AvoidRules: []AvoidRule{},
		Notes:      []SwarmNote{},
	}
	if q == "" {
		if len(playbook) > limit {
			res.Playbook = append(res.Playbook, playbook[:limit]...)
		} else {
			res.Playbook = append(res.Playbook, playbook...)
		}
		if len(recipes) > limit {
			res.Recipes = append(res.Recipes, recipes[:limit]...)
		} else {
			res.Recipes = append(res.Recipes, recipes...)
		}
		if len(avoidRules) > limit {
			res.AvoidRules = append(res.AvoidRules, avoidRules[:limit]...)
		} else {
			res.AvoidRules = append(res.AvoidRules, avoidRules...)
		}
		if len(notes) > limit {
			res.Notes = append(res.Notes, notes[:limit]...)
		} else {
			res.Notes = append(res.Notes, notes...)
		}
		return res
	}

	lowQ := strings.ToLower(q)
	qIdx := buildTokenIndex(ExtractKeywords(q))
	scoreText := func(haystack string, extraTokens []string) float64 {
		lowH := strings.ToLower(haystack)
		var score float64
		if strings.Contains(lowH, lowQ) {
			score += 0.95
		}
		if len(qIdx.tokens) > 0 {
			toks := append([]string{}, extraTokens...)
			toks = append(toks, ExtractKeywords(haystack)...)
			score += semanticSimilarity(qIdx, buildTokenIndex(toks))
		}
		return score
	}

	var scoredP []scoredPattern
	for _, p := range playbook {
		hay := p.Title + " " + strings.Join(p.Commands, " ") + " " + p.FixesErrorSignature + " " + p.Notes
		if sc := scoreText(hay, p.Triggers); sc >= 0.20 {
			scoredP = append(scoredP, scoredPattern{pattern: p, score: sc})
		}
	}
	sort.Slice(scoredP, func(i, j int) bool {
		if scoredP[i].score != scoredP[j].score {
			return scoredP[i].score > scoredP[j].score
		}
		return scoredP[i].pattern.SuccessCount > scoredP[j].pattern.SuccessCount
	})
	for i := 0; i < len(scoredP) && i < limit; i++ {
		res.Playbook = append(res.Playbook, scoredP[i].pattern)
	}

	var scoredR []scoredRecipe
	for _, r := range recipes {
		hay := r.Title + " " + r.FilePath + " " + r.Command + " " + r.VerifyCommand + " " + r.ErrorSignature + " " + r.WhyNote + " " + r.OldSnippet + " " + r.NewSnippet
		if sc := scoreText(hay, r.Triggers); sc >= 0.20 {
			scoredR = append(scoredR, scoredRecipe{recipe: r, score: sc})
		}
	}
	sort.Slice(scoredR, func(i, j int) bool {
		if scoredR[i].score != scoredR[j].score {
			return scoredR[i].score > scoredR[j].score
		}
		return scoredR[i].recipe.SuccessCount > scoredR[j].recipe.SuccessCount
	})
	for i := 0; i < len(scoredR) && i < limit; i++ {
		res.Recipes = append(res.Recipes, scoredR[i].recipe)
	}

	type scoredAvoid struct {
		rule  AvoidRule
		score float64
	}
	var scoredA []scoredAvoid
	for _, a := range avoidRules {
		hay := a.CommandPattern + " " + a.ErrorSignature + " " + a.Reason
		if sc := scoreText(hay, nil); sc >= 0.20 {
			scoredA = append(scoredA, scoredAvoid{rule: a, score: sc})
		}
	}
	sort.Slice(scoredA, func(i, j int) bool {
		if scoredA[i].score != scoredA[j].score {
			return scoredA[i].score > scoredA[j].score
		}
		return scoredA[i].rule.FailCount > scoredA[j].rule.FailCount
	})
	for i := 0; i < len(scoredA) && i < limit; i++ {
		res.AvoidRules = append(res.AvoidRules, scoredA[i].rule)
	}

	type scoredNote struct {
		note  SwarmNote
		score float64
	}
	var scoredN []scoredNote
	for _, n := range notes {
		hay := n.Kind + " " + n.Title + " " + n.Body
		if sc := scoreText(hay, nil); sc >= 0.20 {
			scoredN = append(scoredN, scoredNote{note: n, score: sc})
		}
	}
	sort.Slice(scoredN, func(i, j int) bool {
		if scoredN[i].score != scoredN[j].score {
			return scoredN[i].score > scoredN[j].score
		}
		return scoredN[i].note.TimestampMs > scoredN[j].note.TimestampMs
	})
	for i := 0; i < len(scoredN) && i < limit; i++ {
		res.Notes = append(res.Notes, scoredN[i].note)
	}

	return res
}

// SuggestAdjustments generates real, safe follow-up commands after a failure:
// first from learned Error-to-Fix Playbook rules matching specific (non-generic)
// errSig with domain affinity and non-trivial commands, then from safe
// deterministic shell recoveries (e.g., chmod +x on EACCES, go mod tidy on
// missing go.sum, backoff retry on transient network/timeout errors).
func SuggestAdjustments(
	failedCmd string,
	taskGoal string,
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

	// 1. Learned Error-to-Fix Playbook entries matching a SPECIFIC (non-generic)
	// error signature. Never apply fixes for generic exit_N / command_not_found,
	// never apply trivial print/no-op commands, and verify domain affinity when
	// the fix declares trigger keywords.
	if !IsGenericErrorSignature(errSig) {
		ctxTokens := ExtractKeywords(taskGoal + " " + failedCmd + " " + tailText(output, 400))
		ctxIdx := buildTokenIndex(ctxTokens)
		var fixes []PlaybookPattern
		for _, p := range playbook {
			if !strings.EqualFold(strings.TrimSpace(p.FixesErrorSignature), errSig) || len(p.Commands) == 0 {
				continue
			}
			joinedCmd := strings.Join(p.Commands, " && ")
			if IsTrivialNoOpCommand(joinedCmd) {
				continue
			}
			if len(p.Triggers) > 0 && len(ctxIdx.tokens) > 0 {
				candTokens := append([]string{}, p.Triggers...)
				candTokens = append(candTokens, ExtractKeywords(p.Title+" "+joinedCmd)...)
				if semanticSimilarity(ctxIdx, buildTokenIndex(candTokens)) < 0.12 {
					continue
				}
			}
			fixes = append(fixes, p)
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
	Command       string
	VerifyCommand string
	Strategy      string
	Note          string
}
