package swarm

// BotWorker represents one local concurrent worker bot inside the Agent Swarm
// pool. Bots execute workspace commands, apply learned Playbook patterns,
// record technical notes, and recover from failures with zero LLM token cost.
type BotWorker struct {
	ID               string `json:"id"`
	Name             string `json:"name"`
	Status           string `json:"status"` // idle | running | retrying
	CurrentTaskID    string `json:"currentTaskId,omitempty"`
	CurrentTaskTitle string `json:"currentTaskTitle,omitempty"`
	CurrentCommand   string `json:"currentCommand,omitempty"`
	CompletedCount   int    `json:"completedCount"`
	FailedCount      int    `json:"failedCount"`
	LastActivityMs   int64  `json:"lastActivityMs"`
}

// AttemptLog records one concrete attempt performed by a bot on a task so that
// both users and a woken-up AI can read every command, exit code, error
// signature, and note without repeating failed work.
type AttemptLog struct {
	Attempt        int    `json:"attempt"`
	BotID          string `json:"botId"`
	Command        string `json:"command"`
	Strategy       string `json:"strategy"` // explicit | playbook | error_fix | auto_adjust | bg_recovery | verify
	ExitCode       int    `json:"exitCode"`
	DurationMs     int64  `json:"durationMs"`
	ErrorSignature string `json:"errorSignature,omitempty"`
	OutputTail     string `json:"outputTail,omitempty"`
	Note           string `json:"note"`
	TimestampMs    int64  `json:"timestampMs"`
}

// SwarmTask is one autonomous unit of work executed by the bot pool.
// If Commands is empty and AutoMatchPlaybook is true, the Swarm matches the
// plain-English Goal against its Learned Playbook automatically.
type SwarmTask struct {
	ID                string       `json:"id"`
	Title             string       `json:"title"`
	Goal              string       `json:"goal"`
	Dir               string       `json:"dir"`
	Commands          []string     `json:"commands"`
	VerifyCommand     string       `json:"verifyCommand,omitempty"`
	AutoMatchPlaybook bool         `json:"autoMatchPlaybook"`
	Status            string       `json:"status"` // queued | running | completed | recovered | dead_end | cancelled
	AssignedBotID     string       `json:"assignedBotId,omitempty"`
	MaxRetries        int          `json:"maxRetries"`
	WakeOnDeadEnd     bool         `json:"wakeOnDeadEnd"`
	WakeOnComplete    bool         `json:"wakeOnComplete"`
	SessionTarget     string       `json:"sessionTarget,omitempty"` // same_session | new_session
	SessionTitle      string       `json:"sessionTitle,omitempty"`
	OriginJobID       string       `json:"originJobId,omitempty"`
	Attempts          []AttemptLog `json:"attempts"`
	WinningCommand    string       `json:"winningCommand,omitempty"`
	FinalNote         string       `json:"finalNote,omitempty"`
	CreatedAtMs       int64        `json:"createdAtMs"`
	StartedAtMs       int64        `json:"startedAtMs,omitempty"`
	EndedAtMs         int64        `json:"endedAtMs,omitempty"`
}

// PlaybookPattern is a learned "DO" recipe — either automatically captured
// from technical AI tool calls, self-learned by bots when a task succeeds, or
// explicitly taught by the AI/user.
type PlaybookPattern struct {
	ID                  string   `json:"id"`
	Title               string   `json:"title"`
	Triggers            []string `json:"triggers"`
	Commands            []string `json:"commands"`
	FixesErrorSignature string   `json:"fixesErrorSignature,omitempty"`
	Notes               string   `json:"notes,omitempty"`
	Source              string   `json:"source"` // ai_recorded | swarm_learned | manual
	SuccessCount        int      `json:"successCount"`
	FailCount           int      `json:"failCount"`
	AvgDurationMs       int64    `json:"avgDurationMs"`
	CreatedAtMs         int64    `json:"createdAtMs"`
	LastUsedMs          int64    `json:"lastUsedMs"`
}

// TechRecipe is one compact, strictly structured technical memory record
// captured from AI file edits, small config writes, or verified shell fixes.
// Raw conversational prose is NEVER stored here; every field is bounded and
// secret-scrubbed so swarm_state_v1.json stays tiny and fast to parse.
type TechRecipe struct {
	ID             string   `json:"id"`
	Kind           string   `json:"kind"` // file_edit | file_write | shell_recipe
	Title          string   `json:"title"`
	Triggers       []string `json:"triggers"`
	ErrorSignature string   `json:"errorSignature,omitempty"`
	FilePath       string   `json:"filePath,omitempty"`
	OldSnippet     string   `json:"oldSnippet,omitempty"`
	NewSnippet     string   `json:"newSnippet,omitempty"`
	Command        string   `json:"command,omitempty"`
	VerifyCommand  string   `json:"verifyCommand,omitempty"`
	WhyNote        string   `json:"whyNote,omitempty"`
	Source         string   `json:"source"` // ai_recorded | swarm_learned | manual
	SuccessCount   int      `json:"successCount"`
	CreatedAtMs    int64    `json:"createdAtMs"`
	LastUsedMs     int64    `json:"lastUsedMs"`
}

// AvoidRule is a learned "DO NOT DO" anti-pattern. Bots automatically skip
// commands matching active AvoidRules so they never repeat known dead ends.
type AvoidRule struct {
	ID             string `json:"id"`
	CommandPattern string `json:"commandPattern"`
	ErrorSignature string `json:"errorSignature,omitempty"`
	Reason         string `json:"reason"`
	Source         string `json:"source"` // ai_recorded | swarm_learned | manual
	Immediate      bool   `json:"immediate,omitempty"`
	FailCount      int    `json:"failCount"`
	CreatedAtMs    int64  `json:"createdAtMs"`
	LastSeenMs     int64  `json:"lastSeenMs"`
}

// SwarmNote is one chronological entry in the Swarm Field Notebook.
type SwarmNote struct {
	ID          string `json:"id"`
	Source      string `json:"source"` // bot | ai | user
	Kind        string `json:"kind"`   // success | failure | recovery | dead_end | learned | avoid | bg_job
	TaskID      string `json:"taskId,omitempty"`
	Title       string `json:"title"`
	Body        string `json:"body"`
	TimestampMs int64  `json:"timestampMs"`
}

// SwarmMetrics tracks honest real counts of autonomous executions and AI calls
// saved by letting local bots handle tasks and retries without calling an LLM.
type SwarmMetrics struct {
	TotalTasksCompleted     int `json:"totalTasksCompleted"`
	TotalDeadEnds           int `json:"totalDeadEnds"`
	TotalAutoRecoveries     int `json:"totalAutoRecoveries"`
	TotalPatternsLearned    int `json:"totalPatternsLearned"`
	TotalAvoidRules         int `json:"totalAvoidRules"`
	TotalTechRecipes        int `json:"totalTechRecipes"`
	BackgroundJobsWatched   int `json:"backgroundJobsWatched"`
	BackgroundJobsAutoFixed int `json:"backgroundJobsAutoFixed"`
	EstimatedAiCallsSaved   int `json:"estimatedAiCallsSaved"`
}

// SwarmSnapshot is the full JSON payload served to the Android Swarm panel and
// to AI inspection tools (`swarm_status`, `ocodex-ctl swarm-status`).
type SwarmSnapshot struct {
	WorkerCount       int               `json:"workerCount"`
	MaxSafeWorkers    int               `json:"maxSafeWorkers"`
	DeviceRamMb       int               `json:"deviceRamMb"`
	RamGuardActive    bool              `json:"ramGuardActive"`
	AutoLearnEnabled  bool              `json:"autoLearnEnabled"`
	AutoRecoverBgJobs bool              `json:"autoRecoverBgJobs"`
	StateSizeBytes    int               `json:"stateSizeBytes"`
	Workers           []BotWorker       `json:"workers"`
	Tasks             []*SwarmTask      `json:"tasks"`
	Playbook          []PlaybookPattern `json:"playbook"`
	Recipes           []TechRecipe      `json:"recipes"`
	AvoidRules        []AvoidRule       `json:"avoidRules"`
	Notes             []SwarmNote       `json:"notes"`
	Metrics           SwarmMetrics      `json:"metrics"`
}

// DispatchTaskRequest is the input for creating a new Swarm task.
type DispatchTaskRequest struct {
	Title             string   `json:"title"`
	Goal              string   `json:"goal"`
	Dir               string   `json:"dir,omitempty"`
	Commands          []string `json:"commands,omitempty"`
	VerifyCommand     string   `json:"verifyCommand,omitempty"`
	AutoMatchPlaybook *bool    `json:"autoMatchPlaybook,omitempty"`
	MaxRetries        int      `json:"maxRetries,omitempty"`
	WakeOnDeadEnd     *bool    `json:"wakeOnDeadEnd,omitempty"`
	WakeOnComplete    bool     `json:"wakeOnComplete,omitempty"`
	SessionTarget     string   `json:"sessionTarget,omitempty"`
	SessionTitle      string   `json:"sessionTitle,omitempty"`
	OriginJobID       string   `json:"originJobId,omitempty"`
}

// LearnRequest allows the AI, Android app, or user to record a DO pattern,
// DON'T avoid rule, structured technical recipe, AI observation, or field note.
type LearnRequest struct {
	Kind                string   `json:"kind"` // do | dont | observe | recipe | note
	RecipeKind          string   `json:"recipeKind,omitempty"` // file_edit | file_write | shell_recipe
	Title               string   `json:"title,omitempty"`
	Goal                string   `json:"goal,omitempty"`
	Triggers            []string `json:"triggers,omitempty"`
	Command             string   `json:"command,omitempty"`
	Commands            []string `json:"commands,omitempty"`
	FilePath            string   `json:"filePath,omitempty"`
	OldSnippet          string   `json:"oldSnippet,omitempty"`
	NewSnippet          string   `json:"newSnippet,omitempty"`
	VerifyCommand       string   `json:"verifyCommand,omitempty"`
	WhyNote             string   `json:"whyNote,omitempty"`
	FixesErrorSignature string   `json:"fixesErrorSignature,omitempty"`
	ErrorSignature      string   `json:"errorSignature,omitempty"`
	Reason              string   `json:"reason,omitempty"`
	Output              string   `json:"output,omitempty"`
	IsError             bool     `json:"isError,omitempty"`
	DurationMs          int64    `json:"durationMs,omitempty"`
	Source              string   `json:"source,omitempty"`
}

// SwarmSearchResult holds compact, locally ranked matches across Playbook,
// TechRecipes, AvoidRules, and Field Notes at $0 AI cost.
type SwarmSearchResult struct {
	Query      string            `json:"query"`
	Playbook   []PlaybookPattern `json:"playbook"`
	Recipes    []TechRecipe      `json:"recipes"`
	AvoidRules []AvoidRule       `json:"avoidRules"`
	Notes      []SwarmNote       `json:"notes"`
}

type persistedState struct {
	Version           int               `json:"version"`
	WorkerCount       int               `json:"workerCount"`
	AutoLearnEnabled  bool              `json:"autoLearnEnabled"`
	AutoRecoverBgJobs *bool             `json:"autoRecoverBgJobs,omitempty"`
	Tasks             []*SwarmTask      `json:"tasks"`
	Playbook          []PlaybookPattern `json:"playbook"`
	Recipes           []TechRecipe      `json:"recipes,omitempty"`
	AvoidRules        []AvoidRule       `json:"avoidRules"`
	Notes             []SwarmNote       `json:"notes"`
	Metrics           SwarmMetrics      `json:"metrics"`
}
