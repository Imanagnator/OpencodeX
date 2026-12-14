package cloudws

// Status is the safe public snapshot returned to the Android UI and AI tools.
// Security contract: the real GitHub PAT and the raw random repository name
// are NEVER included in this payload.
type Status struct {
	Connected        bool              `json:"connected"`
	GithubLogin      string            `json:"githubLogin,omitempty"`
	AccountURL       string            `json:"accountUrl,omitempty"`
	WorkspaceCreated bool              `json:"workspaceCreated"`
	WorkspaceID      string            `json:"workspaceId,omitempty"` // 7-digit masked workspace identifier (never the real repo name)
	Visibility       string            `json:"visibility"`            // public | private
	AutoClean        bool              `json:"autoClean"`
	ProxyRunning     bool              `json:"proxyRunning"`
	ProxyPort        int               `json:"proxyPort,omitempty"` // random high loopback port (49152..65535) on 127.0.0.1
	ProxyURL         string            `json:"proxyUrl,omitempty"`
	ScopedKeyMasked  string            `json:"scopedKeyMasked,omitempty"`
	Permissions      []string          `json:"permissions"`
	SecretGuardOn    bool              `json:"secretGuardOn"`
	LastSyncMs       int64             `json:"lastSyncMs,omitempty"`
	LastCleanMs      int64             `json:"lastCleanMs,omitempty"`
	LastBuildStatus  string            `json:"lastBuildStatus,omitempty"`
	RecentRuns       []WorkflowRunInfo `json:"recentRuns"`
	LastError        string            `json:"lastError,omitempty"`
}

// WorkflowRunInfo summarizes one GitHub Actions workflow run inside the Cloud Workspace.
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
	PAT        string `json:"pat"`
	MainURL    string `json:"mainUrl"`
	Visibility string `json:"visibility,omitempty"`
	AutoClean  *bool  `json:"autoClean,omitempty"`
}

type CreateRequest struct {
	Visibility string `json:"visibility,omitempty"`
	AutoClean  *bool  `json:"autoClean,omitempty"`
}

type PushRequest struct {
	Dir     string `json:"dir,omitempty"`
	Message string `json:"message,omitempty"`
}

type PushResult struct {
	CommitSHA      string   `json:"commitSha"`
	FilesUploaded  int      `json:"filesUploaded"`
	FilesSkipped   int      `json:"filesSkipped"`
	SecretsBlocked []string `json:"secretsBlocked,omitempty"`
	Message        string   `json:"message"`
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
	// (`<buildDir>/cloud_builds/run_<id>`, jail-resolved). Blank keeps the
	// legacy behavior: artifacts land under the workspace root.
	BuildDir   string `json:"buildDir,omitempty"`
	PullSource *bool  `json:"pullSource,omitempty"`
	AutoClean  bool   `json:"autoClean,omitempty"`
}

type PullResult struct {
	SourceDir         string   `json:"sourceDir,omitempty"`
	SourceFilesPulled int      `json:"sourceFilesPulled"`
	BuildDir          string   `json:"buildDir,omitempty"`
	ArtifactFiles     []string `json:"artifactFiles"`
	RunID             int64    `json:"runId,omitempty"`
	CleanedAfterPull  bool     `json:"cleanedAfterPull"`
	Message           string   `json:"message"`
}

type CleanRequest struct {
	PullFirst bool   `json:"pullFirst,omitempty"`
	SourceDir string `json:"sourceDir,omitempty"`
}

type CleanResult struct {
	OrphanCommitSHA string      `json:"orphanCommitSha"`
	RunsDeleted     int         `json:"runsDeleted"`
	PulledBefore    *PullResult `json:"pulledBefore,omitempty"`
	Message         string      `json:"message"`
}
