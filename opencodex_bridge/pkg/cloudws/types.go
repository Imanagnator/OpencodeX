package cloudws

import "fmt"

const (
	ModeLocal  = "local"
	ModeGitHub = "github"

	MinPushCooldownSeconds     = 15
	MaxPushCooldownSeconds     = 20
	DefaultPushCooldownSeconds = 18
)

// RepoInfo describes one accessible GitHub repository returned for the Settings
// dropdown selector.
type RepoInfo struct {
	ID            int64  `json:"id"`
	Owner         string `json:"owner"`
	Name          string `json:"name"`
	FullName      string `json:"fullName"`
	Private       bool   `json:"private"`
	DefaultBranch string `json:"defaultBranch"`
	UpdatedAt     string `json:"updatedAt,omitempty"`
}

// RateLimitInfo holds the live GitHub REST API core rate-limit quota.
type RateLimitInfo struct {
	Limit       int   `json:"limit"`
	Used        int   `json:"used"`
	Remaining   int   `json:"remaining"`
	ResetAtUnix int64 `json:"resetAtUnix"`
	UpdatedAtMs int64 `json:"updatedAtMs"`
}

// Status is the safe public snapshot returned to the Android UI and AI tools.
// Security contract: the real GitHub PAT is NEVER included in this payload.
type Status struct {
	Connected            bool              `json:"connected"`
	GithubLogin          string            `json:"githubLogin,omitempty"`
	AccountURL           string            `json:"accountUrl,omitempty"`
	ExecutionMode        string            `json:"executionMode"` // "local" | "github"
	RepoLocked           bool              `json:"repoLocked"`
	LockedRepoFullName   string            `json:"lockedRepoFullName,omitempty"`
	LockedRepoOwner      string            `json:"lockedRepoOwner,omitempty"`
	LockedRepoName       string            `json:"lockedRepoName,omitempty"`
	LockedRepoBranch     string            `json:"lockedRepoBranch,omitempty"`
	LockedRepoPrivate    bool              `json:"lockedRepoPrivate"`
	LocalBuildBlocked    bool              `json:"localBuildBlocked"`
	ProxyRunning         bool              `json:"proxyRunning"`
	ProxyPort            int               `json:"proxyPort,omitempty"` // random high loopback port (49152..65535) on 127.0.0.1
	ProxyURL             string            `json:"proxyUrl,omitempty"`
	ScopedKeyMasked      string            `json:"scopedKeyMasked,omitempty"`
	Permissions          []string          `json:"permissions"`
	SecretGuardOn        bool              `json:"secretGuardOn"`
	PushCooldownSeconds  int               `json:"pushCooldownSeconds"`
	NextPushAllowedAtMs  int64             `json:"nextPushAllowedAtMs,omitempty"`
	CooldownRemainingSec int               `json:"cooldownRemainingSec"`
	RateLimit            RateLimitInfo     `json:"rateLimit"`
	AvailableRepos       []RepoInfo        `json:"availableRepos"`
	LastSyncMs           int64             `json:"lastSyncMs,omitempty"`
	LastBuildStatus      string            `json:"lastBuildStatus,omitempty"`
	RecentRuns           []WorkflowRunInfo `json:"recentRuns"`
	LastError            string            `json:"lastError,omitempty"`
}

// WorkflowRunInfo summarizes one GitHub Actions workflow run inside the locked GitHub Workspace repo.
type WorkflowRunInfo struct {
	ID         int64  `json:"id"`
	Name       string `json:"name"`
	Status     string `json:"status"`     // queued | in_progress | completed
	Conclusion string `json:"conclusion"` // success | failure | cancelled | ""
	Event      string `json:"event"`
	CreatedAt  string `json:"createdAt"`
	UpdatedAt  string `json:"updatedAt"`
}

// ArtifactInfo describes one compiled build artifact produced by GitHub Actions.
type ArtifactInfo struct {
	ID        int64  `json:"id"`
	Name      string `json:"name"`
	SizeBytes int64  `json:"sizeBytes"`
	Expired   bool   `json:"expired"`
	CreatedAt string `json:"createdAt"`
}

type ConnectRequest struct {
	PAT                 string `json:"pat"`
	MainURL             string `json:"mainUrl"`
	PushCooldownSeconds int    `json:"pushCooldownSeconds,omitempty"`
	ExecutionMode       string `json:"executionMode,omitempty"`
}

type LockRepoRequest struct {
	RepoFullName        string `json:"repoFullName"`
	DefaultBranch       string `json:"defaultBranch,omitempty"`
	Private             *bool  `json:"private,omitempty"`
	PushCooldownSeconds int    `json:"pushCooldownSeconds,omitempty"`
	ExecutionMode       string `json:"executionMode,omitempty"`
}

type ModeRequest struct {
	ExecutionMode string `json:"executionMode"` // "local" | "github"
}

type CooldownRequest struct {
	PushCooldownSeconds int `json:"pushCooldownSeconds"`
}

type PushRequest struct {
	Dir     string `json:"dir,omitempty"`
	Message string `json:"message,omitempty"`
}

type PushResult struct {
	CommitSHA           string   `json:"commitSha"`
	FilesUploaded       int      `json:"filesUploaded"`
	FilesSkipped        int      `json:"filesSkipped"`
	SecretsBlocked      []string `json:"secretsBlocked,omitempty"`
	CooldownSeconds     int      `json:"cooldownSeconds"`
	NextPushAllowedAtMs int64    `json:"nextPushAllowedAtMs"`
	Message             string   `json:"message"`
}

type DispatchRequest struct {
	Workflow string            `json:"workflow"`
	Ref      string            `json:"ref,omitempty"`
	Inputs   map[string]string `json:"inputs,omitempty"`
}

type PullRequest struct {
	RunID     int64  `json:"runId,omitempty"`
	SourceDir string `json:"sourceDir,omitempty"`
	// BuildDir optionally selects the base folder for build artifacts
	// (`<buildDir>/github_builds/run_<id>`, jail-resolved). Blank keeps the
	// default behavior: artifacts land under the workspace root.
	BuildDir   string `json:"buildDir,omitempty"`
	PullSource *bool  `json:"pullSource,omitempty"`
}

type PullResult struct {
	SourceDir         string   `json:"sourceDir,omitempty"`
	SourceFilesPulled int      `json:"sourceFilesPulled"`
	BuildDir          string   `json:"buildDir,omitempty"`
	ArtifactFiles     []string `json:"artifactFiles"`
	RunID             int64    `json:"runId,omitempty"`
	Message           string   `json:"message"`
}

// CooldownError is returned when a push is attempted before the configured
// 15..20 second cooldown between pushes has elapsed.
type CooldownError struct {
	RemainingSeconds int
	NextAllowedAtMs  int64
}

func (e *CooldownError) Error() string {
	return fmt.Sprintf("push cooldown active — please wait %ds before pushing again", e.RemainingSeconds)
}
