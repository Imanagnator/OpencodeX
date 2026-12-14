# Changelog

All notable changes to **OpencodeX** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Planned
- Optional interactive PTY terminal view (`$PREFIX/bin/bash`) inside the app.
- Additional CLI agent runners behind the Go bridge (`127.0.0.1:1244`).

## [5.2.0] - 2026-12-14

Project Spaces: the drawer is reorganized around projects, the Files/Git panels are scoped to the current chat, and the global "Main Workspace" is removed.

### Added
- **Project Space (drawer top section):** a list of projects with a **New project** add option. Creating a project with a custom name makes one folder (`files/home/projects/<name>`) **and one chat inside it** in a single step. The whole folder is treated as the project's source code.
- **Per-chat folders for normal chats:** every new chat gets its own scratch folder (`files/home/sessions/chat-<timestamp>/`) — everything the AI creates in that session stays inside it. Attachments land in the current chat's folder too.
- **Scoped Downloads:** with a chat folder selected, the Files panel header ZIP button downloads the whole folder (project source code or session artifacts) and each file row can be downloaded individually.
- **Go bridge:** `POST /api/bridge/git/clone` accepts an optional `dir` (jail-resolved) so repositories clone into the current chat's folder; `POST /api/bridge/cloud/pull` accepts an optional `buildDir` so build artifacts land under `<chat folder>/cloud_builds/run_<id>` and stay visible in the scoped Files panel. Both keep the legacy workspace-root behavior when omitted.

### Changed
- **Drawer layout:** Projects (folder + add) on top, then normal chat history with **New chat** below it — project chats show a folder icon and their project name. The old **Workspaces** section and the **New folder** footer button are removed; the **Main Workspace** no longer exists in the UI.
- **Files panel (yellow folder icon):** shows ONLY the current chat's content — the project folder for a project chat, the session folder for a normal chat — instead of the whole workspace tree. Empty state explains that files appear after the first message.
- **Git panel:** scoped to the current chat's directory (project folder = project repo).
- **Session list aggregation:** chats are aggregated across the default root, all project folders and per-chat folders, sorted by recency; deleting a chat unbinds its project and prunes the chat's own folder only when completely empty (created files are never deleted).
- Agent prompts, permission/form polling and project chat creation are scoped to the session's own directory.

### Technical
- New `ProjectStore` (`filesDir/projects_v1.json`): persistent project registry (id, name, folder, bound session id) that survives process death; covered by `ProjectStoreTest`.
- Engine session `location.directory` remains the single source of truth for per-chat scoping; the bridge jail (`files/home`) still protects every filesystem operation.

## [5.1.0] - 2026-12-13

OpencodeX Cloud Workspace: Encrypted GitHub Login, Local Scoped Loopback Proxy, Hidden Random Build Repository, Remote Compilation, Source + Artifact Download & Auto-Clean Repo Purge.

### Added
- **GitHub Cloud Settings Tab (Right Below BYOAK Harness):**
  - Added a dedicated `GitHub Cloud` tab directly below `BYOAK Harness` in Settings (and a quick-access card right below BYOAK Harness in App Settings).
  - Supports pasting a GitHub Personal Access Token (PAT) and any GitHub main link (`https://github.com/xxxxx`, `github.com/xxxxx`, or `https://github.com/xxxxx/abcd` — repo subpath is stripped automatically to detect the main account).
  - Encrypts the GitHub PAT at rest using Android Keystore **AES-256-GCM** (`KeyVault`) and automatically rehydrates the local scoped proxy when the bridge boots.
- **Local Scoped Loopback Proxy & Hidden Random Workspace Repo (`pkg/cloudws`):**
  - Tapping **Create Cloud Workspace** first searches the user's GitHub account for an existing OpencodeX Cloud Workspace repo (reconnecting automatically after logout & re-login), or creates a new randomly named repository (`ocx-cw-<12-hex>`, Public default for unlimited free CI with Private option) if none exists or the user deleted it.
  - Raw repository name stays hidden in the UI and AI status responses (displaying `"Cloud Workspace Created"` + a masked 7-digit Workspace ID `CW-xxxxxxx`).
  - Launches a dedicated device-only loopback proxy on `127.0.0.1:<random high port>` converting the real PAT into a custom local API key (`ocx_cw_...`) with **hardcoded `contents` + `actions/workflows` permissions locked strictly to that single workspace repo**; real PATs are never passed into workspace files, AI prompts, or logs and are actively scrubbed from responses.
- **Secret Guard, Build Download & Clean-While-Connected Workflow:**
  - **Push Local → Cloud** scans files before upload and blocks sensitive paths (`.env`, `.jks`/`.keystore`, `.pem`/`.key`, `google-services.json`, `secrets.properties`, `id_rsa`) as well as raw GitHub PATs or private key headers.
  - **Pull Source & Build** safely downloads and extracts both repository source (`workspace/cloud_source/`) and compiled GitHub Actions artifacts (`workspace/cloud_builds/run_<id>/`) with zip-slip path-traversal protection and cross-host `Authorization` header stripping.
  - **Clean Cloud Repo Contents** purges all files, Git history (via an orphan root commit), and completed workflow runs inside the remote repo while keeping the Cloud Workspace connected for future builds.
  - Exposed full Cloud Workspace tools to both OpenCode (`ocodex-ctl cloud-status|cloud-push|cloud-dispatch|cloud-runs|cloud-pull|cloud-clean` + updated `AGENTS.md`) and BYOAK Harness (`cloud_status`, `cloud_push`, `cloud_dispatch`, `cloud_pull`, `cloud_clean`).

## [5.0.3] - 2026-12-13

Agent Swarm Recipe `--verify` Enforcement, Explicit Recipe Triggers & Trigger-Pollution Guard + Instant Microsoft Edge Neural TTS Streaming Fix + Native Downloadable Offline Natural Neural Voices (Sherpa-ONNX + Piper VITS).

### Fixed
- **Enforced `--verify` on Agent Swarm Tasks & Matched Technical Recipes:**
  - When a task or matched `TechRecipe` specifies `VerifyCommand`, worker bots now actually execute `VerifyCommand` inside the task workspace right after the primary command exits `0`, record a dedicated `"verify"` `AttemptLog`, and reject completion (falling back to alternatives or escalating to `dead_end`) whenever verification exits non-zero.
  - Added `--verify` to `ocodex-ctl swarm-add` and `verify_command` to the BYOAK `swarm_dispatch` tool.
- **Preserved Explicit Recipe `--trigger` Keywords:**
  - `Learn(kind="recipe")` now routes through `ObserveTechRecipeWithTriggers`, preserving caller-supplied explicit triggers verbatim instead of overwriting them with auto-extracted title/command words.
- **Stopped Trigger Pollution, Tightened Goal Matching & Sanitized Legacy State:**
  - Passive Playbook/Recipe reuses (`swarm_learned`, `ai_recorded`) no longer merge unrelated goal words into existing patterns' `Triggers`; only explicit `manual` edits widen triggers.
  - Trivial no-op commands (`echo`, `printf`, `true`, `:`, `pwd` without redirection) are no longer auto-learned into the DO Playbook.
  - Raised `MatchPlaybook` and `MatchTechRecipes` thresholds to `0.34` and added specificity filtering so single generic action verbs (like `"verify"`) cannot spuriously match unrelated multi-word goals (like `"neg verify fail"`).
  - Added automatic `sanitizeLegacyStateLocked()` migration on bridge startup to strip stale pre-v5.0.2 generic `exit_N` error bindings and non-manual trivial `echo` Playbook entries from existing on-device `swarm_state_v1.json` files.
- **Fixed Microsoft Edge Neural TTS Loading Hangs:**
  - Reordered Edge Neural TTS transports to try **Direct TLS RFC-6455 first** (8s connect / 12s read, zero `permessage-deflate` overhead) with OkHttp HTTP/1.1 fallback (10s), eliminating 42-second combined stalls.
  - Replaced premature `FileInputStream.use` + `prepareAsync()` with safe synchronous `MediaPlayer.prepare()` on `Dispatchers.IO` (8s timeout), fixing silent `onPrepared` hangs on MIUI/ColorOS/Samsung ROMs.
  - Upgraded playback to **chunk-by-chunk streaming with background prefetch**, so long responses begin speaking on chunk 1 immediately instead of waiting for every chunk to finish downloading.
  - Added a 5-second init watchdog on Android `TextToSpeech` fallback so the loading spinner can never stay stuck.

### Added
- **Downloadable Native Offline Natural Neural Voices (Sherpa-ONNX v1.13.8 + Piper VITS `int8`):**
  - Added `OfflineNeuralTtsManager` with 13 verified natural neural voice packs (English US/UK, Hindi, Spanish, French, German, Portuguese, Arabic — ~20 MB each) downloaded on demand alongside the official Sherpa-ONNX ARM64 engine (~16 MB once), adding zero bloat to the APK.
  - Added a zip-slip-safe Go stdlib `extract-tbz2` subcommand (`libbridge.so extract-tbz2 --src ... --dst ...`) so `.tar.bz2` neural runtime and voice packs extract natively without external tools.
  - Added a 2-tab **Online (300+) | Offline Native (Download)** Voice Picker and quick download manager directly inside **App Settings → Voice & Read Aloud**, with live download progress, preview, use, and delete controls, plus automatic preference for any downloaded offline neural voice before falling back to robotic Android device TTS.

## [5.0.2] - 2026-12-13

Agent Swarm Correctness & Best-Hybrid Upgrade (Immediate DO-NOT-DO Enforcement, Honest `recovered` Status, Local `$0`-Cost Memory Search, 1-Line Recipe `whyNote`, Compact `--summary`) + Dual-Transport Microsoft Edge Neural TTS Fix & Live Diagnostics.

### Fixed
- **Immediate DO-NOT-DO Enforcement (Strike #1):**
  - Explicit avoid rules taught via `ocodex-ctl swarm-learn --type dont`, BYOAK `swarm_learn(kind="dont")`, or the Swarm UI are now marked `immediate: true` (`source: "manual"`) and block immediately on the very first run, while passive failure observations still require `failCount >= 2` so one-off flakes don't over-block.
  - Added `IMMEDIATE` badge and strike-#1 indicator on manual avoid rules in `AgentSwarmPanel`.
- **Prevented Generic `exit_N` & Trivial `echo` Fixes from Masking Real Failures:**
  - Added `IsGenericErrorSignature` (`exit_*`, `command_not_found`) and `IsTrivialNoOpCommand` (`echo`, `printf`, `true`, `:`, `pwd` without file redirection) guards so unrelated or trivial commands can never be auto-bound as `error_fix` rules or applied to mask real command failures.
  - Added domain-affinity checks on `error_fix` suggestions when triggers are present.
  - Separated honest task status **`recovered`** (amber badge in UI, `Recovered with:`) from clean **`completed`** (green badge, `Won with:`) whenever a task failed initially and succeeded only via a fallback or auto-adjusted command.
- **Microsoft Edge Neural TTS on Real Android Devices (Dual-Transport + Live Diagnostics):**
  - Added IPv4-first DNS resolution (`ipv4FirstDns`) and a dedicated HTTP/1.1 OkHttp WebSocket client (eliminating carrier IPv6 hangs, HTTP/2 ALPN mismatches, and `permessage-deflate` negotiation issues) plus a secondary raw-TLS RFC-6455 WebSocket transport (`synthesizeViaRawTlsSocket`) with verified TLS hostname checking if OkHttp fails.
  - Aligned `X-Timestamp` frames with server clock-skew adjustments (`jsDateTimestamp(currentAdjustedEpochSeconds())`) and added a lightweight `HEAD` clock-skew probe on `HTTP 403`.
  - Switched `MediaPlayer` playback to `FileInputStream.fd` for reliable audio playback on OEM Android ROMs and improved offline fallback voice matching by locale and gender.
  - Surfaced live engine status (`Microsoft Neural TTS` vs `Android device TTS`) and exact fallback error diagnostics directly inside both **App Settings → Voice & Read Aloud** and the **Microsoft Neural Voices** picker dialog.

### Added
- **Best-Hybrid Swarm Memory Upgrade (Zero Chat Bloat, 256 KB Cap):**
  - Added fast `$0`-cost local memory search across Playbook, Technical Recipes, Avoid Rules, and Field Notes: `Engine.Search`, `GET /api/bridge/swarm/search`, BYOAK `swarm_search` tool, `ocodex-ctl swarm-search --query "..." [--limit 6]`, `BridgeWorkspaceClient.searchSwarm`, and live search filters in the Playbook and Recipes tabs of `AgentSwarmPanel`.
  - Added optional 1-line `whyNote` (max 140 chars) on `TechRecipe` (CLI `--type recipe --why "..."`, BYOAK `swarm_learn`, and displayed cleanly in `AgentSwarmPanel`).
  - Added compact low-token `ocodex-ctl swarm-status --summary` output and full `--type recipe` flags (`--recipe-kind`, `--file`, `--old`, `--new`, `--verify`, `--why`), and updated OpenCode's auto-generated `AGENTS.md`.

## [5.0.1] - 2026-12-13

Agent Swarm Engine Hardening: Structured Technical Memory (Zero Chat Bloat + 256 KB Cap), Synonym & Action-Verb Plain-English Matcher, 4 GB RAM Concurrency Guard, and Passive Background Job Monitoring + Auto-Recovery.

### Added
- **Structured Technical Memory (`TechRecipe`, No Chat Prose Bloat):**
  - Captures compact, reusable technical recipes across **BYOAK Harness** (`opencodex_bridge/pkg/harness/agent.go`), **OpenCode**, and **BYOAK Direct** (`OpenCodeSwarmObserver.extractStructuredRecipes`): file edits (`filePath` + `oldSnippet` + `newSnippet` paired with the next passing `bash` `verifyCommand`), compact writes (`<= 500 B`), and clean single-line fenced shell commands (automatically stripping comments, placeholders, and secrets — never storing conversational prose).
  - Enforces a hard **256 KB** size cap on `swarm_state_v1.json` with deterministic pruning so memory stays small and fast to parse on mobile.
  - Added a dedicated **Recipes** tab to `AgentSwarmPanel` showing diff snippets, file paths, verify commands, 1-tap **Run Recipe / Run Verify**, and deletion, plus `kind="recipe"` support in the `swarm_learn` tool.
- **Synonym & Action-Verb Expansion (Zero-Token Local Matching):**
  - Added canonical action-verb/synonym groups (`build/compile/assemble/apk`, `test/verify/check/pytest`, `fix/repair/patch/heal`, `install/deps/tidy/sync`, `push/publish/deploy`, etc.) plus lightweight suffix stemming to `MatchPlaybook` and `MatchTechRecipes` so plain-English prompts hit learned patterns reliably at $0 AI token cost.
- **4 GB RAM Android Device Safety Guard:**
  - Reads `/proc/meminfo` (`DetectMemoryProfile`) to cap parallel Swarm workers safely (`<= 4.5 GB RAM` → max 2 bots; `<= 6.5 GB` → 3; `<= 9.5 GB` → 4; `> 9.5 GB` → 6) and serializes subprocess launches through a 1-slot `lowMemGate` whenever live `MemAvailable < 450 MB` during Light Sleep.
  - Updated `AgentSwarmPanel` to respect `maxSafeWorkers` and display live RAM guard status, JSON memory footprint (`KB/256KB`), and background-job watcher counters.
- **Background Process Monitoring Linked into Agent Swarm:**
  - Added `ControlHub.OnJobFinished` callback wired into `swarmEng.OnBackgroundJobFinished` so Swarm passively watches every local background job, records successful jobs into the DO Playbook and failures into Avoid/Notes, and (when `autoRecoverBgJobs` is ON, default) intercepts failed background jobs to auto-retry/recover them with Swarm bots before waking the AI.

## [5.0.0] - 2026-12-13

Agent Swarm Engine: Local Multi-Bot Autonomous Execution, Self-Healing Pattern Recovery, Always-Learning DO Playbook & DON'T Avoid Rules, Passive AI Technical Recording, and Dead-End AI Escalation.

### Added
- **On-Device Agent Swarm Engine (`opencodex_bridge/pkg/swarm/`):**
  - Runs a configurable concurrent pool of local worker bots (`Bot-1..Bot-6`, default 3) executing jailed workspace tasks in parallel at **$0 AI token cost**.
  - **Self-Healing & Pattern Adjustment Loop:** When a command fails, bots classify the error signature (`permission_denied`, `missing_dependency`, `git_divergence`, `network_error`, `timeout`, `command_not_found`, etc.), log detailed technical notes, automatically adjust using learned Error-to-Fix rules or deterministic recoveries (e.g. `chmod +x`, `go mod tidy`, `git fetch --prune && git pull --rebase`, backoff retry) and fallback commands, and retry until the task succeeds.
  - **True Dead-End AI Wake Escalation:** Bots only wake up the AI via `swarm_dead_end` + Agent Clock when every available pattern and recovery has been exhausted, delivering a structured **Dead-End Field Report** of every attempt, command, exit code, error signature, output tail, and bot note so the AI never repeats failed work.
  - **Always-Learning DO Playbook & DON'T Avoid Rules:** Persisted atomically to `$HOME/.opencodex/swarm_state_v1.json` with automatic secret/token redaction and destructive-command filtering.
    - **Plain-English Reuse:** Future tasks can be dispatched with plain-English goals alone; bots automatically score and execute matching Playbook patterns.
    - **Auto-Record Technical AI Executions:** Passively observes real `bash` tool executions from both **BYOAK Harness** (directly inside the Go bridge) and **OpenCode** (via `OpenCodeSwarmObserver` on Android), automatically capturing working commands into the DO Playbook, linking error-to-fix recoveries, and recording repeated failures as DON'T Avoid Rules.
- **Native AI Swarm Tools & CLI:**
  - Added native BYOAK Harness tools: `swarm_dispatch`, `swarm_status`, and `swarm_learn`.
  - Added `ocodex-ctl swarm-add`, `ocodex-ctl swarm-status`, and `ocodex-ctl swarm-learn` subcommands and updated OpenCode's auto-generated `AGENTS.md`.
- **Android Agent Swarm Command Center (`AgentSwarmPanel`):**
  - New top-bar Swarm hub button with live active-bot (green) and dead-end alert (red) indicators.
  - 4-tab slide-over workspace panel: **Swarm** (AI calls saved telemetry, 1–6 bot scaler, auto-learn toggle, live worker cards, plain-English/command dispatcher, expandable attempt timelines with Retry / Stop / Send to AI), **DO Playbook** (source badges, success rates, 1-tap Run with Bot, + Teach DO), **DON'T Avoid** (blocked anti-patterns + Unblock), and **Notes** (chronological Swarm Field Notebook).

## [4.9.1] - 2026-12-13

Critical Microsoft Edge Neural TTS protocol fix (Sec-MS-GEC v2) + reliability and background wake-up fixes.

### Fixed
- **Microsoft Edge Neural TTS (Real 300+ Neural Voices Now Active):**
  - Upgraded `EdgeTtsEngine` from deprecated v1 `Sec-MS-GEC` (`1-143.0.3650.75` + plain SHA-256, which Microsoft's live servers now reject with `HTTP 403 Forbidden`) to Microsoft's current **Sec-MS-GEC v2** DRM algorithm (`2-143.0.3650.75` + CS64 & custom-initialized SHA-256 digest), eliminating forced fallback to Android basic TTS so every selected Microsoft Neural voice speaks with its true neural voice.
  - Formatted SSML `<voice name='...'>` using Microsoft Edge's canonical server voice identifier (`Microsoft Server Speech Text to Speech Voice (locale, Name)`) with full support for regional and script subtags (e.g., `bn-IN-TanishaaNeural`, `zh-CN-liaoning-XiaobeiNeural`, `iu-Latn-CA-TaqqiqNeural`).
  - Removed manual `Accept-Encoding` header from WebSocket upgrade requests and added matching `Sec-Fetch-*` headers to the 300+ voice catalog fetch.
  - Moved temporary MP3 disk writes and cleanup off the Main thread onto `Dispatchers.IO`, and added playback generation sequence guards so stopping or switching voices can never race with stale `MediaPlayer` or fallback TTS callbacks.
  - Added a one-tap **Test** button and live engine status label in **App Settings → Voice & Read Aloud** (`Playing via Microsoft Neural TTS` vs `Offline fallback · using device voice`).
- **Agent Clock Background Reliability:**
  - Fixed `OpenCodeForegroundService` persisting BYOAK Harness background wake conversations back to `HarnessThreadStore` while honoring `SAME_SESSION` (keeps full conversation history) vs `NEW_SESSION` (starts a clean labeled thread).
  - Fixed `OpenCodeForegroundService` getting stuck on `"Agent Clock waking up…"` notification if a scheduled alarm fired for a deleted or missing clock ID.
- **Safety & Code Hygiene:**
  - Removed unsafe `!!` non-null assertions in `ChatExportEngine` PDF page generation.
  - Migrated deprecated Material icon references to `Icons.AutoMirrored.Outlined.*` (`HelpOutline`, `OpenInNew`, `Send`, `CallSplit`, `Undo`) and removed deprecated `Locale(lang, region)` constructors.

## [4.9.0] - 2026-12-13

Full Message Action Bar & Popup Menu (Share, Copy, Branch in new chat, Export to Docs / MD / PDF, See thinking steps, Read Aloud) + Strong GNU AGPL-3.0 Licensing & Attribution Protection.

### Added
- **Redesigned Assistant Message Action Bar & Popup Menu:**
  - Clean footer under every AI reply: **Share**, **Copy** (with checkmark flash), **More menu (`⋮`)**, and **Microsoft Neural TTS Speaker** anchored on the right (no thumbs up/down clutter).
  - Rounded dark popup menu featuring:
    - **Branch in new chat**: forks the conversation from that reply into a new session/thread across OpenCode (`POST /api/session/:id/fork` with `messageID`), BYOAK Harness, and BYOAK Direct.
    - **Export to Docs (`.docx`)**: pure-Kotlin OOXML document generator with headings, bold/code spans, shaded monospace code blocks, and attribution footer — opens cleanly in Google Docs, Microsoft Word, and LibreOffice.
    - **Export as MD (`.md`)**: clean Markdown export including agent/model metadata and collapsible thinking steps.
    - **See thinking steps**: dedicated modal viewer displaying all reasoning steps and tool execution traces for that reply, with one-tap copy.
    - **Export as PDF (`.pdf`)**: native Android `PdfDocument` multi-page A4 renderer with margins, pagination, styled headings, bullets, and shaded code boxes.
    - **Active Model Footer**: displays `Used <provider/model>` at the bottom of the popup menu.
  - **Save to Phone or Share/Open Sheet**: every Docs/MD/PDF export lets you either save directly to device storage (zero-permission Android Storage Access Framework) or open/share immediately via `FileProvider`.
- **Strong Copyright, Copyleft License & Attribution Notice (Tamal Mitra):**
  - Upgraded repository license from MIT to the official verbatim **GNU Affero General Public License v3.0 (AGPL-3.0-or-later)** (`LICENSE`), requiring source disclosure and mandatory credit for all copies, forks, derivative APKs, and network/cloud deployments.
  - Added formal **`NOTICE`** file covering mandatory attribution (`Copyright © 2026 Tamal Mitra`), trademark/brand protection for **OpencodeX** / `dev.ocodex`, and third-party acknowledgments.
  - Added an in-app **Copyright & License** card and full scrollable **License & Attribution Notice** viewer inside **App Settings**.

## [4.8.0] - 2026-12-12

Copy Chat & Per-Message Actions, Microsoft Free Neural Voice TTS (300+ voices), Silent-by-Default Agent Clock Alarms, and Fixed Agent Clock Session Resume with Autonomous Same/New Session Targeting.

### Added
- **Copy Chat & Per-Message Action Bar:**
  - Every assistant and user message now has compact Copy and Read Aloud / Stop controls directly underneath (plus Edit & Reuse on user messages and instant checkmark confirmation on copy).
  - One-tap **Copy chat** pill right next to the session title copies the entire conversation in Markdown across all three agent modes (OpenCode, BYOAK Harness, and BYOAK Direct).
- **Microsoft Edge Neural TTS (300+ Free Natural Voices):**
  - Native `EdgeTtsEngine` using OkHttp WebSocket + Microsoft Edge Read Aloud neural voice synthesis (`Sec-MS-GEC` token generation, automatic HTTP 403 clock-skew recovery, Markdown-to-speech cleaning, sentence chunking, and `MediaPlayer` streaming playback).
  - Dedicated **App Settings → Voice & Read Aloud** section with a searchable 300+ voice picker (search by language, country, voice name, or gender), live speaker preview for every voice, speech speed chips (`0.8x`, `1.0x`, `1.2x`, `1.4x`), and honest offline fallback to Android device TTS when disconnected.
- **Silent Agent Clock Alarms by Default + Opt-In Sound Toggle:**
  - Agent Clock alarms now fire silently by default (dedicated `opencodex_agent_clock_silent` channel with no sound or vibration) so autonomous AI automation doesn't wake the user.
  - Added **App Settings → Agent Clock alarm sound** toggle (default OFF) backed by a separate `opencodex_agent_clock_audible` channel for users who want audible alarm ringing.
- **Agent Clock Bot Session Automation (Same Session Default + Optional New Named Session):**
  - Added `sessionTarget` (`same_session` default vs `new_session`) and optional `newSessionTitle` across `AgentClockStore`, the **Agent Clock** panel UI, Go bridge `ControlEvent`, `ocodex-ctl clock/job-start --session --session-title`, and BYOAK Harness `agent_clock_schedule` / `background_job` tools.
  - Added `HarnessThreadStore` so BYOAK Harness conversations persist across Deep Sleep full app closures too.

### Fixed
- **Agent Clock Deep Sleep Session-Reset Bug:** Fixed the cold-start race condition where waking from Deep Sleep dispatched prompts before `reloadSessions()` finished populating sessions — causing OpenCode to open a brand-new session instead of resuming the AI's current session. Wake-ups now fetch fresh server sessions directly, guard `reloadSessions` during wake, restore and load the exact saved session synchronously (or create a custom-named new session when requested), and pass `explicitSessionId` directly to `sendPrompt`.
- Fixed background OpenCode wake-ups in `OpenCodeForegroundService` to include the local bridge `/api/opencode/x/` prefix and honor `sessionTarget` / `newSessionTitle`.

## [4.7.0] - 2026-12-12

Workspace Downloads, AI Agent App-Close Capacity, and the two-mode Agent Clock (Deep Sleep exact alarms + Light Sleep background job watcher) — all wired end-to-end across the Go bridge, Android AlarmManager/ForegroundService, BYOAK Harness tools, OpenCode CLI (`ocodex-ctl`), and Jetpack Compose UI.

### Added
- **Workspace Downloads (zero-permission Android SAF):**
  - Download any single file (text or binary, up to 100 MiB) from the Files panel overflow menu or directly inside the File Editor header / binary read-only screen via `ActivityResultContracts.CreateDocument`.
  - Download any folder or the entire current workspace as a `.zip` archive via the Files panel top-bar Download button or folder overflow menu.
  - Streaming jail-safe Go bridge endpoint `GET /api/bridge/fs/zip` (skips symlinks and build junk like `.git`, `node_modules`, `.gradle`, `build` by default; 2,500-file / 150 MiB cap), plus a canonical jail-checked local fallback in `WorkspaceExporter` so exports still work even when the bridge is stopped.
- **AI Agent App-Close Capacity (opt-in with 5-second safety countdown):**
  - Native BYOAK Harness tool `close_app` (`reason`, `mode="full"|"minimize"`) and OpenCode CLI command `ocodex-ctl close` (`$PREFIX/bin/ocodex-ctl`).
  - Controlled by **App Settings → Allow AI to close app** (default OFF). When enabled, displays a live 5-second cancellable banner (`Cancel` / `Close now`) showing the AI's reason before cleanly shutting down or minimizing. When disabled, shows a non-destructive notice banner with `Dismiss` / `Close now`.
- **Two-Mode Agent Clock & Local Background Jobs:**
  - **Deep Sleep (Full App Close + Exact Alarm Clock):** Designed for Git/CI/cloud tasks. Persists prompt, session, workspace, and active agent mode in `AgentClockStore`, schedules a real Android `AlarmManager.setAlarmClock`, cleanly closes OpencodeX, wakes the device over the lock screen like an alarm clock (`USE_FULL_SCREEN_INTENT` + `setShowWhenLocked` / `setTurnScreenOn` when locked; high-priority heads-up notification + optional background auto-run or optional overlay when screen is active), and auto-dispatches the saved prompt. Survives reboots via `AgentClockBootReceiver`.
  - **Light Sleep (Background Mode + Local Job Watcher):** Designed for local commands. Starts detached local commands on the Go bridge (`/api/bridge/jobs/start`, `/api/bridge/jobs`, `/api/bridge/jobs/kill`, 16 KiB rolling output tail), keeps the engine alive in `OpenCodeForegroundService` so you can switch to other apps (`moveTaskToBack`), and immediately wakes the AI with exit code + output tail when the job exits (or when a backup timer fires).
  - **AI & User Controls:** Dedicated slide-over **Agent Clock** panel (alarm icon in top bar with active dot) to schedule Deep/Light Sleep clocks, monitor live countdowns and local background jobs, trigger `Run now`, or cancel/stop jobs. Both BYOAK Harness (`agent_clock_schedule`, `background_job`) and OpenCode (`ocodex-ctl clock`, `ocodex-ctl job-start`) can arm clocks and background jobs natively.
  - **App Settings Autonomy & Permissions Checklist:** Live Green/Amber status rows with one-tap Android Settings intents for Unrestricted Background (Battery Optimization), Exact Alarms & Reminders, Full-Screen Alarm Wake, Notifications, and optional Display Over Other Apps, plus a configurable autonomous wake-up chain cap (`1x`, `3x` default, `5x`, `10x`) to prevent runaway loops.

### Security
- **Scoped `OCODEX_CONTROL_TOKEN` isolation:** Preserves the v4.5.3 P1-6 boundary where `BRIDGE_AUTH_TOKEN` is scrubbed from OpenCode's child environment. The Go bridge mints a separate per-boot `OCODEX_CONTROL_TOKEN` accepted *only* on `/api/bridge/control/request` and `/api/bridge/jobs/*` (never on `/api/bridge/fs/*`, `/api/bridge/git/*`, or `/api/bridge/harness/*`), enabling `$PREFIX/bin/ocodex-ctl` without expanding filesystem or credential privileges.

### Honest Notes / Platform Limits
- Android 10+ background activity launch restrictions mean that while you are actively using another app (screen unlocked), an alarm shows a high-priority heads-up notification + runs the prompt in the background by default unless you optionally grant *Display over other apps* in App Settings. When the screen is locked/off, `USE_FULL_SCREEN_INTENT` wakes the screen and opens OpencodeX directly like an alarm clock.
- Local background commands run in Light Sleep require the foreground service and Unrestricted Battery Optimization; closing the app fully (Deep Sleep) intentionally stops local processes.

## [4.6.0] - 2026-12-12

Interactive Git, a real PTY fix, hardened resumable downloads, search that sees hidden directories, six locales, and the last fingerprint removed from `/health` — the v4.6 items promised in the 4.5.4 report's "known gaps" list, each verified against the actual source or the upstream binary before changing it.

### Added
- **Interactive Git panel: selective stage/unstage, discard, branches, pull/push (§3.8).** The bridge gains six authenticated endpoints — `git/stage` (`git add -- <paths>` / `git reset -q HEAD --` with an unborn-HEAD fallback to `git rm --cached`), `git/discard` (tracked: restore from index; untracked: delete after a jail-safety re-check; directories refused), `git/branches` (`for-each-ref` with current/upstream markers), `git/branch` (create+checkout / switch, refname-validated), `git/pull` (`--ff-only` so a diverged branch fails loudly instead of silently creating an unresolvable merge) and `git/push` (falls back to `push -u origin <branch>` for the first push; detached HEAD rejected; `GIT_TERMINAL_PROMPT=0` so network git fails fast instead of hanging on a credential prompt Android can never answer). The panel shows every changed file as a row (`XY` status chip, rename source, tap for per-file diff) with stage / unstage / discard actions (discard asks for confirmation; untracked files say so), a branch list with switch-on-tap plus a create field, and Pull/Push buttons. Path validation (`..`, absolute paths, NUL, >200 entries) happens before anything reaches git.
- **Localized resources for six locales.** `values-zh-rCN`, `values-hi`, `values-bn`, `values-es`, `values-fr`, `values-ar` ship the full 15-string set (app name, notification channel, all `cd_*` a11y descriptions) translated by hand — the app had exactly one `res/values` before.

### Fixed
- **`opencode-pty` now works on Android — the v4.5.4 "hardcodes /tmp" diagnosis was wrong, and the probe now tests the truth (P0 follow-up).** Strings and source of the shipped 0.6.0 binary (verified against upstream `packages/process-daemon/src/daemon/unix.rs` at the pinned OpenCode ref): the daemon reads its control-socket root from `OPENCODE_PTY_SOCKET_DIR` and falls back to a hardcoded `/tmp` **only when the variable is unset**; the runtime dir comes from `--runtime-dir` / `XDG_STATE_HOME`. The v4.5.4 probe cleared the environment and set only `TMPDIR`, so the socket root still fell back to `/tmp` → `EACCES` → "Permission denied" → the daemon got disabled on every device. Now `RuntimeEnvironment` exports `OPENCODE_PTY_SOCKET_DIR=$PREFIX/tmp` (the OpenCode client spawns the daemon detached *without* an env override, so it inherits it), the probe reproduces the exact production env (`XDG_STATE_HOME` + `OPENCODE_PTY_SOCKET_DIR`), verdict markers are contract-keyed (`usable:0.6.0:r2` — every upgraded install re-probes exactly once), and a binary parked as `opencode-pty.disabled` by v4.5.4 is restored before the re-probe. The graceful-disable path remains as the honest fallback if a device still fails.
- **`/api/bridge/health` returns only `{ok:true}` — the last runtime fingerprint is gone.** Even `opencode.running` told an unauthenticated local caller whether the engine had finished booting. The boot loop only ever read `ok` from it (verified at `waitForBridgeHealth`); running+port already come from the authenticated `/api/bridge/status`.
- **Search includes hidden directories by default (P2-4 follow-up).** `includeHidden` is now tri-state: absent = search `.github`/`.vscode`/`.devcontainer` (the new default), explicit `false` = old behavior, `true` = unchanged. Always-junk dirs (`.git`, `node_modules`, `build`) stay excluded for every caller. Regression tests pin all three modes.
- **Download resume hardened: no more 416 brick, no cross-URL corruption.** The v4.5.4 `.part` resume had two defects found by audit: a `.part` that reached full size but died before the rename made every retry send `Range: bytes=<full>-` and get `416 Range Not Satisfiable` **forever** (now 416 finalizes a part that satisfies the size contract, otherwise resets cleanly), and the fallback release URL could append *different* bytes onto an old `.part` (now a `.part.url` sidecar pins a part to one upstream URL). Permanent 4xx errors drop the stale part; transient failures keep it; `TermuxBootstrapManager.downloadTo` (pty tarball) gained the same Range/resume/sidecar machinery plus an in-call 3-attempt retry with backoff — it previously deleted the `.part` on every exit, so any failure restarted from byte 0.
- **Search skips `.config`-only exception removed** — the special case existed only for the old default-off behavior; with hidden dirs included by default the walk logic is uniform.

### Known gaps carried forward (honest)
- A real device run is still required to confirm the pty probe flips to `usable:0.6.0:r2` on hardware (the fix is verified against the upstream binary's own source, not against a phone).
- Push/pull over HTTPS remotes need credentials embedded in the remote URL or a helper; SSH needs a key — the panel says so instead of pretending auth away.
- GitFileRow action buttons follow the app's existing dense-panel 30 dp sizing rather than the 48 dp Material touch-target recommendation.

## [4.5.4] - 2026-12-11

Hotfix release driven by the on-device v4.5.3 test & review report (AI agent running inside the app's own bridge/OpenCode stack). Every reported issue was re-verified against the source before changing it.

### Fixed — P0
- **dpkg wrapper generated with an extra quote — every `apt install` failed after every engine restart (P0).** The 4.5.3 hook generator emitted `exec "…/dpkg.real" "$@""` (one stray `"`), which `sh -n` rejects with `Syntax error: Unterminated quoted string`. One-character fix in `TermuxBootstrapManager`, plus a regression test that pins the exact last line and runs `sh -n` over the generated script (when a shell is available). The 4.5.3 on-device symptom — manually fix the wrapper, app restarts at 10:19, wrapper broken again — is gone for good.
- **`opencode-pty` can never start on Android, and the app now knows it (P0).** The upstream daemon hardcodes `/tmp` for its runtime state, which the app UID cannot create (`EACCES`, reproduced with strace on device). 4.5.3 still installed it and exported `OPENCODE_PTY_BIN` unconditionally, so every shell call paid a failed daemon spawn, a WARN line and a leaked state dir (252 dirs on device). The engine now **probes** the daemon once per version with the real runtime env: on failure the binary is moved aside (`opencode-pty.disabled`), the env var stays unset, the verdict is cached in a version-keyed marker under `$PREFIX/libexec/ocodex/`, and the ~3 MB re-download is skipped on every boot. A future daemon that honors `TMPDIR` re-probes automatically. Empty/lock-only pty state dirs are also purged on every boot regardless of age.

### Fixed — P1
- **Package installs can no longer OOM-kill the app unnoticed (incident report §3.2).** A 310 MB `apt-get install jadx openjdk-17` alongside UI + bridge + OpenCode pushed the device to load 19.76 / 116 MB free and got the whole runtime restarted by the LMK. `/api/bridge/exec` now runs a **preflight** for package-manager commands (apt/apt-get/pkg/dpkg/npm/pip/cargo/…): it refuses with a clear, actionable 400 when `MemAvailable < 800 MB` or free disk `< 500 MB`. Normal commands are never affected.
- **Bootstrap download is pinned and hash-verified (P1-2).** Setup used to pull `releases/latest` with only a 5 MB size check. It now pins `bootstrap-2026.12.06-r1+apt.android-7` (33,106,174 bytes, SHA-256 `ec8a753279a52b2499a60eaf9845aba34c1e079726ebd5eab0ce6287312b94ba`, verified 2026-12-11), fails **closed** on a hash mismatch before extraction, and supports a user mirror file (`$HOME/.config/ocodex/bootstrap-mirror-url.txt`) that can change where the archive comes from — never what is accepted. The CA bundle is structurally validated (50–500 PEM certificates) and its SHA-256 is logged at install time; it is deliberately not hash-pinned because Mozilla rotates the set monthly.
- **API keys are encrypted at rest (P1-3).** All provider keys, the remote-server password and every BYOAK harness key are now stored via the Android Keystore (AES-256-GCM, `KeyVault`), not plaintext XML — anything running as the app UID (package scripts, agent shells) could previously read them. Legacy plaintext values migrate transparently on the next save; a broken keystore degrades to an explicitly marked value instead of bricking the app; a lost keystore key yields "" and the user re-enters the key.

### Fixed — P2
- **`/api/bridge/health` no longer fingerprints the runtime; `?token=` auth removed (P2-6).** The unauthenticated endpoint now returns only `{ok, opencode.running}` — version, uptime and the OpenCode port moved behind auth on `/api/bridge/status`, and the app's boot loop (`waitForOpenCodeViaBridge`) reads the port from the authenticated status endpoint. Tokens in URLs leak via logs/history/referrers, so the query-param fallback is gone (Bearer header only).
- **Over-limit `timeoutMs` values are rejected, not silently ignored (P2-4).** `/api/bridge/exec` answers `400` for `timeoutMs > 120000` (it used to silently fall back to the 30 s default — the exact mechanism that killed the 310 MB apt install mid-download), and `git/clone` answers `400` above its 900 s cap. Boundary values still work.
- **Search: hidden directories opt-in and multiple hits per file (P2-4).** `fs/search` accepts `includeHidden` (default unchanged) so `.github`/`.vscode`/`.devcontainer` are searchable, and returns up to 3 content matches per file with line numbers instead of exactly one.
- **`patch-prefix` only rewrites dpkg-owned files and logs every change (P2-5).** The walker reads `$PREFIX/var/lib/dpkg/info/*.list` and restricts byte-patching to package-owned paths — a user file under `$PREFIX` containing `com.termux` is no longer silently rewritten. Without a dpkg database (fresh bootstrap) the historical full walk remains so the post-update self-heal keeps working. Every patched path is now logged.
- **Setup downloads resume and pre-check disk space (P2-6).** `.part` files are kept on failure and retried with `Range: bytes=<len>-` (206 → append, 200 → restart), so interrupted 32/68 MB downloads no longer restart from byte 0; downloads refuse to start when free disk is below a floor (600 MB for bootstrap/OpenCode).

### Documented — P3 (verified boundaries, code changed where honest)
- **`OPENCODE_PASSWORD` boundary documented (§3.12).** Verified against the actual code paths: bridge-spawned shells never see it (`shellEnv` is a fixed env set, no `os.Environ()` pass-through) and it cannot be removed from the OpenCode child env without breaking bridge↔OpenCode Basic auth (the bundled binary's only credential mechanism). Shell children spawned by OpenCode inherit its env — an upstream limitation, now stated in `Manager` KDoc instead of implied fixed.
- **`LocalNetworkProxy` marked as intentionally unwired (§3.13).** The class has unit tests but no production call site since v4.5.3's direct-DNS fix; its KDoc now says exactly that (diagnostic/escape-hatch utility, not part of the boot path).

### Known gaps carried to v4.6 (not pretended fixed)
- Git panel still lacks staging/branch/pull/push and a `-z` porcelain parser (§3.8) — UI feature work, separate release.
- Crash/LMK diagnostics (`onTrimMemory` logging, "why did the engine restart?" surface, redacted export) (§3.2 items 5–6).
- Dedicated long-running package-job API with progress/cancel (the preflight guard above is the v4.5.4-scope minimum the report asked for).

## [4.5.3] - 2026-12-11

Hotfix release driven by the on-device v4.5.2 test & review report (AI agent running inside the app's own bridge/OpenCode stack). Every fix below was verified against the source before changing it.

### Fixed — relocation & package manager (P0)
- **APT/dpkg relocation no longer self-destructs (P0-1).** The `DPkg::Post-Invoke` pass walked the entire `$PREFIX` — including OpencodeX's own hook scripts, whose `--from="com.termux"` flags were byte-rewritten to `--from="dev.ocodex"`, turning every later fresh install into a `dpkg: unable to stat './data/data/com.termux'` failure. `patch-prefix` now **never touches its own tooling** (`libexec/ocodex/`, `bin/patch-prefix`, `bin/dpkg`, `bin/dpkg.real`, `etc/apt/apt.conf.d/99-ocodex-relocate` are protected paths in the Go walker), and the generated hooks additionally store the source package as a split shell literal (`"com.""termux"`, verified in `sh`/`dash`/`bash` to concatenate back to `com.termux`) so the raw bytes can never match. Verified by new Go regression tests.
- **Hooks survive app updates (P0-2).** Hook scripts used to embed the APK's native-library path, which Android rewrites on every install/update — after an update `relocate-debs` exited 127 (`libbridge.so: not found`). The bridge binary is now kept at the stable path `$PREFIX/libexec/ocodex/libbridge.so` (auto-refreshed when size/mtime change) and the hooks point there. Hooks are also **re-installed on every engine boot** (`ensureRuntimeHooks`), not only during first-time setup.

### Fixed — security & isolation (P1)
- **Jail escape via symlinks closed in file search and harness grep/glob (P1-1).** `fs/search` followed symlinked entries with `os.ReadFile` and returned snippets of files outside the private home (reproduced on device with `sources.list`). Search, grep and glob walkers now skip symlinked entries entirely; regression tests included (read/write remain symlink-safe as before).
- **Exec/harness timeouts actually bound wall-clock time (P1-2).** Commands run in their own process group (`Setpgid`), the context timeout SIGKILLs the whole group, and `WaitDelay` bounds pipe waits — `sleep 5` under a 500 ms timeout now returns after ~0.5 s instead of ~5 s. Applies to `/api/bridge/exec`, all git endpoints and the harness `bash` tool.
- **Bounded shell output (P1-3).** `/api/bridge/exec` caps captured output at 1 MiB and the harness `bash` tool at 256 KiB with an explicit `…[output truncated — N more bytes were dropped]` marker, instead of buffering unbounded generator output in RAM (OOM risk).
- **Missing directories are rejected, not silently replaced (P1-4).** `exec`, `files` list and `git/status` return `400 "directory not found: …"` for explicit but missing dirs — `git init` in a nonexistent dir used to run against the workspace root. `git/status` now jail-resolves like the other git endpoints.
- **Cloud backup disabled (P1-5).** `android:allowBackup="false"` — provider API keys in SharedPreferences and the private `files/home` (OpenCode DB, chats, `opencode.json`, workspace) no longer go to Google Backup or device-to-device transfer. The bundled sample `backup_rules`/`data_extraction_rules` XMLs are no longer referenced.
- **Bridge token scrubbed from the OpenCode child environment (P1-6).** `BRIDGE_AUTH_TOKEN` (the bridge's own inbound Bearer secret) is stripped from the env of the managed `opencode serve` process, so package-install scripts and tool shells can no longer read it.
- **DNS no longer hardcoded to 8.8.8.8/1.1.1.1 (P1-7).** `resolv.conf` is generated from the device's real DNS servers (`ConnectivityManager` → `LinkProperties`) on every engine boot, with a public-resolver fallback — networks that block Google/Cloudflare DNS can now resolve apt/git/model traffic.

### Fixed — reliability & UX (P2)
- **Git panel: untracked files & unborn HEAD now diff correctly (P2-1).** `git diff` shows synthetic new-file diffs for untracked files (capped at 20), falls back to `git diff --cached` on a fresh repo instead of printing the raw `fatal: ambiguous argument 'HEAD'`, and all git invocations run with `-c core.quotepath=false -c color.ui=false` so unicode filenames stop appearing C-quoted. Committing from a subdirectory now stages only that directory (`git add -A -- .`), not the whole repository.
- **Clone timeout errors surface (P2-11).** A timeout-killed git is no longer treated as a normal non-zero exit — clone responses now carry `error: "git timed out after …"`.
- **OpenCode health probe can no longer false-positive on the SPA fallback (P2-2).** A boot only counts as healthy when the probe gets a 2xx **JSON** body (the `/global/health` HTML fallback used to pass as healthy).
- **Unknown `/api/bridge/*` routes return a real JSON 404 (P2-5)** instead of falling through to the OpenCode proxy.
- **Unauthenticated `/api/bridge/health` no longer leaks the OpenCode binary path, port details or capability (P2-6)** — the app's boot loop only needs `ok`/`opencode.running`/`opencode.port`, which stay.
- **Editor writes preserve file permissions (P2-3)** — an existing 0644 file no longer becomes 0600 after saving; new files default to 0644.
- **5 MB editor-write attempts now say the truth (P2-10)** — the write path returns `413` with the editor limit instead of "invalid json or body too large".
- **Stale `~/.local/state/opencode/pty/` runtime dirs are purged (P2-9)** — dirs older than 24 h without live daemon state (`service.json`) are removed on boot (206 leaked dirs were found on device).
- **Extensionless files (README, Makefile, Dockerfile, AGENTS.md, …) are now content-searched (P2-4)**, still guarded by the UTF-8/no-NUL sniff.
- **`exec` uses the same shell resolution as the harness** (bash → prefix sh → system shells), removing a duplicate code path.

### Fixed — build & docs (P3)
- **Bridge version is generated from `version.properties` (P3-1)** via `-ldflags "-X main.bridgeVersion=…"` in `scripts/build_bridge.sh` (which also writes `bridge-manifest.json`) — the bridge can no longer report a stale version like "4.1.1" while the app is on 4.5.x.
- README target-SDK and APK-size claims corrected (targetSdk = 28 by design for `execve()`; APK ~21 MB).

### Known limitation (documented, not hidden)
- The bundled `opencode-pty` 0.6.0 daemon (upstream binary pinned by OpenCode 2.4.6) hardcodes `/tmp`, which is not writable inside the Android sandbox — the daemon still cannot start on-device, so "background commands survive restarts" remains unavailable in this release. OpencodeX keeps installing it (harmless; OpenCode falls back to direct spawns) and now cleans up the runtime dirs it leaks. A real fix requires an upstream daemon honoring `TMPDIR`/`XDG_RUNTIME_DIR`.

## [4.5.2] - 2026-12-10

### Fixed
- **Right-side Settings icon boxes are now crisp compact squares (`64dp × 64dp`) aligned flush with the `64dp` left header bar.** Eliminated the elongated `96dp` vertical stretch so the top right-rail square matches the left window header height cleanly.
- **Strict backend isolation of BYOAK API keys from OpenCode.** Saving or deleting a BYOAK provider API key or custom BYOAK endpoint no longer registers live credentials onto the OpenCode server (`createApiKeyCredential`), no longer restarts the OpenCode engine, and no longer injects BYOAK keys (`OPENROUTER_API_KEY`, `OPENAI_API_KEY`, `DEEPSEEK_API_KEY`, etc.) into OpenCode's environment — eliminating cross-leakage into `OpenCode server credentials` and stale-key `401` background poll errors in OpenCode.

### Added
- **Dedicated BYOAK Harness Logger (`ByoakHarnessLogger`) & live log console in BYOAK Settings.** Records BYOAK mode switches, bridge-only runtime boots, agent profile changes, key pool additions/removals, dynamic model fetches, harness runs, tool calls/results, key rotations (moved out of OpenCode logs), user stops, and errors in a dedicated scrollable console with **Copy logs** and **Clear** buttons.
- **Saved BYOAK provider key list with remove buttons.** Saved BYOAK provider keys are now listed (masked) directly inside **Settings → BYOAK Harness** with individual delete buttons so users can cleanly remove expired or unwanted keys anytime.

## [4.5.1] - 2026-12-10

### Improved
- **Icon-only Settings right rail with taller category boxes.** Removed the redundant text labels from the right vertical tab rail in Settings (since the left main window header already displays the full section icon and title), slimming the rail to `64dp` for a wider main window and enlarging each tab box (`96dp` tall with `38dp` centered icons and TalkBack labels).
- **Strict separation of OpenCode vs BYOAK Harness Agent Settings.**
  - **OpenCode window** now strictly holds only OpenCode features: mode activation banner, local OpenCode engine controls/setup, remote OpenCode server URL/password, live OpenCode server credentials, and OpenCode engine logs.
  - **BYOAK Harness window** now strictly holds the complete BYOAK system in one dedicated place: BYOAK bridge status card, up to 4 parallel BYOAK Harness agents with 12-key rotating pools & dynamic models, BYOAK Direct Chat, saved BYOAK provider API keys, and custom OpenAI-compatible BYOAK endpoints.

### Fixed
- **Replaced every remaining instance of the old split black/white OpencodeX logo.** Updated `TerminalBrandBadge` (drawer header & sheets), `OnboardingTour`, `drawable-nodpi/ic_launcher_full.png`, `drawable/ic_launcher_background.xml` (`#141414`), and all five density fallbacks (`mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` and circular `ic_launcher_round.png`) to use the clean uploaded OpenCode robot artwork consistently everywhere.

## [4.5.0] - 2026-12-10

### Added
- **Max AI Dark Gray & White default theme + 5-theme selector.** The default app palette is now matte dark gray (`#141414` / `#1B1B1B` / `#232323`) with crisp white accents (`#FFFFFF`), modeled on clean monochrome AI workspaces. Users can customize the look anytime in **Settings → App Settings → Appearance**: **Dark Gray (Default)**, **Light**, **Pure Black (AMOLED)**, **Emerald Studio**, or **System**.
- **Dedicated uploaded icons for OpenCode and BYOAK Harness Agent.** Added clean, centered raster artwork (`drawable-nodpi/ic_agent_opencode.png` and `drawable-nodpi/ic_agent_byoak.png`) for both agent modes across the top toggle, chat empty state, drawer agent threads, and separated settings panes.
- **Upper-mid agent mode logo switch in the chat header.** Removed the logo from in front of `OpencodeX` on the left of the top bar and placed an interactive two-icon pill switch in the upper-mid center of the chat header so users can toggle directly between **OpenCode** and **BYOAK Harness Agent** with one tap.
- **Strict three-state traffic-light connection indicator.** Unified connection dots and status labels across the chat top bar, engine status card, and App Settings: **Green** = Connected, **Yellow** = Connecting, **Red** = Disconnected.
- **Separated two-pane Settings windows.** Redesigned full-screen Settings into a dedicated two-pane layout with a left active content window (displaying the chosen section title/subtitle at the top with its own independent scroll pane) and a right vertical category rail (`App Settings`, `OpenCode`, `Harness BYOAK`, cleanly structured for adding future dedicated windows):
  - **App Settings:** Theme picker with live swatches, active agent quick switcher, unified connection & build diagnostics, intro tour replay, reset, and full exit.
  - **OpenCode:** Dedicated engine status card, start/restart/stop/reconnect/re-run setup controls, remote server URL/password, 9 provider keys + credentials, custom `opencode.json` providers, and engine logs.
  - **Harness BYOAK:** Dedicated BYOAK Harness Agent setup (up to 4 agents, 12-key rotating pools with `+` adder, dynamic model fetcher, system prompt, tools toggle) plus preserved BYOAK Direct Chat fallback.

### Verified
- All v4.4.0 features preserved intact: single-flight engine boot, Files & Git panels, parallel BYOAK Harness agent threads, 12-key rate-limit rotation, chronological chat ordering, streaming Stop button, and full exit sequence.
- Added Robolectric unit tests covering the new 5-theme palette resolution/persistence and three-state Green/Yellow/Red connection indicator rules across all agent modes.

## [4.4.0] - 2026-12-10

### Added
- **BYOAK is now a true agent harness (Claude-Code-style architecture).** Switching to the BYOAK agent system no longer runs a plain chat completion: the Go bridge (`libbridge.so`) hosts a full agentic tool loop — `POST /api/bridge/harness/run` — with Claude Code's native tool set implemented on-device: `bash` (relocated Termux shell), `read` (line-numbered, jailed), `write`, `edit` (exact string replace), `glob` (**-aware, newest-first), `grep` (regex across workspace text files) and `todo_write` (run checklist). The loop calls the model → executes requested tools inside the app-private jail → feeds results back → repeats (max 25 turns per run, 50 hard cap), streaming every step as typed SSE events the chat renders as tool cards. The default system prompt is a faithful adaptation of the Claude Code agent contract (plan with todos, verify edits, keep going until done); profiles can override it. Both wire dialects are supported natively: **Anthropic Messages API** (`x-api-key`, `anthropic-version` — the API Claude Code itself uses, so Claude keys finally work in BYOAK) and **OpenAI-compatible** `chat/completions` with function tools.
- **Up to 12 API keys per agent with automatic rotation.** When the provider answers 429 / rate-limit (or rejects a key as invalid) and more keys remain, the SAME call is retried on the next key of the pool — the only sanctioned repeat in the app (a rejected request never streamed content, so nothing is ever double-billed) — and a `key_rotation` event surfaces it in the chat ("Key #1 hit a rate limit — switched to key #2") plus the engine log. Pool exhaustion fails honestly ("All 12 API keys hit rate limits…"). Keys are trimmed/deduplicated bridge-side and capped at 12.
- **Dedicated BYOAK agent harness setup tab.** Settings → Agent system → "BYOAK agent harness setup" opens a full-screen page: create up to **4 agent profiles** (name, provider chips incl. Anthropic/OpenAI/Groq/DeepSeek/xAI/Mistral/Together/OpenRouter/Gemini-compat or a custom endpoint with an explicit API dialect), edit each with a masked key list, the **+ icon to add keys** (pool counter n/12), dynamic model fetch, optional system prompt, and a tools on/off switch. OpenCode remains the default and primary agent system; the harness card shows the active agent's summary.
- **Dynamic model fetching everywhere BYOAK is active.** The chat model picker and the harness tab no longer show OpenCode's engine catalog when the user is on a BYOAK system: for harness profiles the picker lists the provider's live models (`GET /v1/models` for Anthropic, `GET {base}/models` for OpenAI-compatible — via the bridge so the key pool rotates on rate limits), plus a manual-ID fallback; the v4.2.2 direct-chat mode gets the same treatment (its fetched list replaces the engine catalog there too). The top-bar pill shows the active agent + its model instead of OpenCode's selection.
- **Two agents can work at the same time.** Each harness profile has its own chat thread (drawer → "Agent threads" with a live busy dot); sends are guarded per profile, not globally, so Agent 1 keeps running while the user chats with Agent 2 — different tasks, different key pools, concurrent SSE runs through the bridge. Stop only cancels the visible agent's run; full exit cancels all.
- **Bridge-only harness runtime.** In harness mode the app starts `libbridge.so --autostart=false` (a ~2s boot) instead of the full 50s OpenCode engine — the tool loop, Files and Git panels all run through the bridge, and the SSE/OpenCode handshake is skipped while the snapshot is bridge-only. The runtime shares the v4.2.2 single-flight boot lock and process registry with the full engine, so the two boot paths can never spawn competing bridges; switching to the engine replaces the bridge-only process cleanly.
- New Robolectric tests: agent-mode wire compatibility, harness profile persistence round-trip (incl. 12-key pools), endpoint resolution rules, and canonical conversation reconstruction of `tool_use`/`tool_result` pairs.

### Fixed
- **Version files are consistent again.** `version.properties` had drifted (4.2.3/b13 while the shipped tag was v4.3.0, so tagged APKs were named v4.2.3); it now tracks the release (4.4.0/b14) and the Go bridge boot string matches (`opencodex-bridge 4.4.0`).

### Improved
- Harness threads share the v4.3.0 chat upgrades automatically: chronological order, bottom-anchored scroll, streaming indicator on the newest bubble (now also driven by the per-agent busy state), export, and the full-size composer Stop button now routes to whichever system is answering (harness/direct/engine).

## [4.3.0] - 2026-12-10

### Fixed
- **Chat thread order was upside-down (the "1 > 2 > 3" bug).** The OpenCode server answers `GET /session/:id/message` NEWEST-FIRST and the app rendered that list top-to-bottom, so sending "1", "2", "3" in order displayed "3" at the top and "1" just above the composer (user screenshot on v4.2.2). Every server-ordered message list is now normalized to chronological order — oldest at the top, newest at the bottom — at the single ViewModel boundary that loads session messages. Because the whole thread now ends with the newest message, the streaming indicator, the auto-follow scroll and the export action are all automatically correct again (previously the streaming state could even attach to the OLDEST bubble, since it keyed off `lastIndex` of the reversed list). Stable sort keeps messages with tied/missing timestamps in their server order instead of jumping.

### Added
- **Real Exit button — "Exit OpencodeX (close everything)".** In the conversations drawer footer and in Settings → Reset & exit, behind a confirm dialog. It is a genuine full exit, not "move to back": cancels any in-flight reply, disconnects the SSE stream, stops the local engine (the Go bridge's SIGTERM handler shuts the native OpenCode server down first), stops the foreground service, removes its notification, then finishes the task and ends the app process (`exitProcess(0)`). Idempotent — safe in BYOAK direct mode when no engine is running. Workspace, chats and API keys stay saved on the device.
- **Official OpencodeX logo inside the app.** The in-app brand mark (top bar, drawer header, chat empty state, full-screen Settings header) now renders the robot artwork — the plain raster copy of the launcher icon — instead of the former generic `>_` terminal glyph, so the app's inner logo matches the launcher icon.
- **Settings footer version line** (`OpencodeX v4.3.0 · local Go bridge on 127.0.0.1:1244`) so users can report the exact build.

### Improved
- **Composer Stop button is now a real button.** While a reply streams, the whole 36dp send slot becomes the Stop button (red-tinted, bordered) — previously only the 18dp icon inside it was clickable, a tap target far too small on a phone.
- **Scroll-to-bottom pill off-by-one fix.** It targeted `threadMessages.lastIndex` in a list whose index 0 is the session pill, so it landed one bubble short of the newest message; it now targets the true last item of the list (also covering the workspace-changes card).
- **Export chat availability in BYOAK mode.** The drawer's Export action used to be permanently disabled in BYOAK direct mode (it checked the engine session messages only); it now checks the thread that is actually visible.

### Verified
- Engine boot remains single-flight (v4.2.2 fix untouched); the exit path reuses the same idempotent `stopEngine()`, so repeated stops cannot resurrect the v4.1.x "Local Go bridge & OpenCode stopped." spam.
- The full-exit sequence ends with `exitProcess(0)` only AFTER the engine and service are stopped, so no bridge, OpenCode or `opencode-pty` process is orphaned (the bridge's signal handler stops OpenCode before exiting).

## [4.2.2] - 2026-12-09

### Fixed
- **Engine boot race — two supervisors killed each other's bridge (the "not working" boot loop).** Verified against the real device log: two `startEngineBlocking` calls ran concurrently (app-open auto-boot colliding with a send-fallback boot / setup-completion boot / service restart), the old entry check only short-circuited a *fully* Running engine, so both spawned `libbridge.so`; the loser failed to bind `127.0.0.1:1244` (`address already in use`), its supervisor logged `Bridge exited while booting OpenCode`, and its failure path called the global `stopEngine()` — **killing the winner's healthy bridge and OpenCode**. That produced the observed cascade: repeated launches, `Local Go bridge & OpenCode stopped.` spam, a bogus `did not become ready within 50s`, and eventually two separate full boots. Fixes:
  - Engine boots are now single-flight: the entire boot sequence is serialized behind a boot lock; a second caller waits, then early-returns when the first boot reached Running (or performs a serial retry when it failed — exactly what the send-fallback wants).
  - `stopEngine()` no longer logs/changes state when nothing was running, so racing supervisors cannot stack identical "stopped." lines.
  - The bridge stdout reader only reports "exited unexpectedly" while its process is still the registered bridge — a failed bind (superseded boot) no longer logs scary WARN lines for a bridge that never served traffic.
- **Go bridge version string** now matches the app (`opencodex-bridge 4.2.2` in the boot log instead of the stale `4.1.1`).

### Added
- **Full-screen Settings tab.** Settings now opens as a real full-screen page (own header + close, scrollable, all sections in one place: agent system, engine controls, re-run setup, theme, remote server, BYOAK keys, custom providers, logs, reset) instead of the small 560dp bottom popup. The other sheets (first-run setup, model picker) keep their original popup style.
- **Agent system switch — OpenCode stays the default and primary.** Settings → Agent system:
  - **OpenCode (default · primary)** — the full local coding engine, exactly as before.
  - **BYOAK direct chat** (opt-in) — the composer streams straight from the user's own OpenAI-compatible API with no engine round-trip: well-known providers with a saved key (OpenAI, Groq, DeepSeek, xAI, Mistral, Together, OpenRouter, Google Gemini's compatibility layer) or any custom provider saved in the BYOAK section. Provider picker + model picker (real `GET {base}/models` fetch with a manual-ID fallback), persisted across restarts. Anthropic is documented as engine-only (its API is not OpenAI-compatible).
  - Direct chat is real streaming SSE (`chat/completions`, `stream:true`), shares the same chat UI, renders in a separate thread, exports with the drawer's export action, and obeys the token-bleed rules: exactly one POST per send, no automatic retries ever, history capped to the last 40 messages, working Stop button (the composer stop routes to the active system), failures reported honestly and empty reply bubbles removed.
  - In BYOAK mode slash commands show a clear "engine feature" toast instead of silently failing; OpenCode mode is untouched.

## [4.2.1] - 2026-12-09

### Fixed
- **App force-closed immediately on launch (v4.2.0 regression).** The one-time feature tour loaded the app icon with Compose's `painterResource(R.mipmap.ic_launcher)`. On Android 8.0+ that resource resolves to the `<adaptive-icon>` XML (an `AdaptiveIconDrawable`), and `painterResource` only supports raster and vector drawables — for anything else it throws `IllegalStateException: Only VectorDrawables and rasterized drawables can be loaded via painterResource`. Since `minSdk` is 26 and the tour is the very first screen whenever `onboarding_completed` is unset (every fresh install and every device upgrading from v4.1.1 or earlier), the throw hit during the first composition and killed the app before anything rendered. The tour now renders a dedicated plain raster copy of the uploaded artwork (`drawable-nodpi/ic_launcher_full.png`); the launcher icons themselves are untouched.

### Verified
- `painterResource` is used with `R.mipmap.*` nowhere else in the codebase (repo-wide grep, single former call site); all shipped launcher/notification PNGs validated as well-formed images; adaptive-icon XML references (`ic_launcher_background` vector, foreground/monochrome bitmaps) are consumed only by the system launcher, which supports adaptive icons natively.

## [4.2.0] - 2026-12-09

### Added
- **One-time feature tour (first launch).** On a fresh install — and exactly once for existing users upgrading to v4.2.0 — a 5-page full-screen tour shows everything the app can do (engine setup, BYOAK keys, chat & workspace tools), with a live setup progress page, a jump straight into Settings, Back/Next navigation and a single **Proceed** that lands in a clean chat. The completed flag is persisted (`onboarding_completed`), so it never nags again; **Settings → Show intro tour again** replays it on demand, and system Back counts as "seen it" instead of trapping the user.
- **Full BYOAK (bring-your-own-API-key) system in Settings:**
  - **9 well-known providers** — the existing Anthropic / OpenAI / Gemini / OpenRouter plus new Groq, DeepSeek, xAI, Mistral and Together chips. Keys persist locally and are injected as the providers' standard environment variables (`GROQ_API_KEY`, `DEEPSEEK_API_KEY`, `XAI_API_KEY`, `MISTRAL_API_KEY`, `TOGETHER_API_KEY`) at engine boot, same proven path as the original four.
  - **Custom OpenAI-compatible providers** — provider ID + display name + base URL + API key + model IDs, written (merged, never overwriting unrelated config) into `~/.config/opencode/opencode.json` under the `provider` map with `npm: "@ai-sdk/openai-compatible"` (format verified against the config schema served for the bundled engine line). Ollama, LM Studio, vLLM, internal gateways — anything that speaks the OpenAI API. Managed entries are listed with base URL/model summary and deletable; the engine restarts automatically after changes (never while a reply is streaming).
- **New launcher icon from the user's artwork.** The uploaded mirrored black/white robot design ships verbatim as the legacy `ic_launcher` / `ic_launcher_round` bitmaps; on modern launchers the adaptive icon renders the extracted white robot glyph (thresholded from the artwork's clean right half, mirrored back to full symmetry) over the Deep Dark `#0A0C10` base, plus a dedicated `ic_launcher_monochrome` layer for themed icons and a flat white `ic_notification` status-bar glyph (replacing the full-colour mipmap that rendered as a blob).

### Fixed
- **Chat direction was upside-down.** The thread is now anchored to the bottom like every normal chat app: short conversations hug the composer and grow upward; scrolling only engages once content overflows. Auto-follow is also fixed for streaming — the view tracks the growing reply (previously only item-count changes scrolled, and always, even while the user was reading history), and scrolling up to read no longer gets yanked back down.
- **Duplicate/lost-cost API-call hardening:**
  - `addProviderApiKey` persisted the key only if the live `POST /api/credential` call succeeded — a failed request threw away the key entirely even though the guaranteed env-var delivery path never needed the server call. Local persistence now happens first; live registration is best-effort and its outcome is reported honestly in the toast.
  - A prompt whose HTTP POST failed after the engine already accepted it (timeout / dropped connection) restored the composer text and reported failure, inviting the user to send the same prompt twice and pay twice. The send path now re-checks the session: if it is actually running, the prompt is treated as delivered and the composer stays cleared.
  - `/commands` could be fired while a prompt request was still in flight (no `isSending` guard on `runCommand`).

### Verified
- `/api/credential` endpoints (`credential.remove`, `POST /api/credential/{id}/activate`, `integration.connect.key`) confirmed present in the OpenCode 2.4.x API docs; the custom-provider wire format confirmed against the published `config.json` schema (`provider` map remains a supported, non-removed surface alongside the newer `providers` encoding).

## [4.1.1] - 2026-12-09

### Fixed
- **OpenCode process daemon (`opencode-pty`) was missing on device.** Verified against the real artifacts: the Bionic OpenCode `.deb` (`bd-loser/opencode-bionic` v2.4.6, ships only `usr/bin/opencode`) and the upstream `opencode-linux-arm64-musl.tar.gz` (ships only `opencode`) both lack the daemon, so every shell command logged `process daemon unavailable; spawning shell command instead` (`Executable not found in $PATH: "opencode-pty"`) and background commands died with the server instead of surviving restarts. The app now installs the official npm `@opencode/pty-linux-arm64-musl@0.6.0` daemon (static ARM64 musl ELF — runs unmodified on Android) into `$PREFIX/bin/opencode-pty`: SHA-1 verified against the registry `dist.shasum`, extracted with a streaming ustar parser, chmod 0755. Installed one-time at engine boot (covers already-set-up devices) and as a dedicated setup step for fresh installs; also pinned via `OPENCODE_PTY_BIN` in the child env (`packages/core/src/persistent-pty/daemon.ts` resolves `process.env.OPENCODE_PTY_BIN || "opencode-pty"`). Non-fatal by design: if the download fails, OpenCode falls back to direct spawns exactly as before.
- **Permanent Android watcher log spam.** Verified against the v2.4.6 sources: config discovery (`packages/core/src/config/watch.ts`) keeps an "entries" watch on the parent of every config candidate up to `/` and `/etc`, which the Android sandbox always rejects with `EACCES: permission denied`, and `@parcel/watcher` has no native Android backend so every directory watch logs `watcher backend not supported` first. Both families are harmless by design and unfixable inside the sandbox; the bridge now suppresses exactly those two line shapes (any other watch error, and the daemon warning, stay visible) and emits one summary line (`suppressed N benign Android file-watcher log lines …`) so nothing is silently hidden.

### Verified
- Filter behavior pinned by a new bridge unit test (`TestAndroidWatcherNoiseIsFiltered`): EACCES ancestor watches + backend-fallback lines suppressed; non-EACCES watch failures, daemon warnings, watcher-started lines and server startup lines stay visible.

## [4.1.0] - 2026-12-09

### Fixed
- **The engine was never truly reachable: OpenCode 2.4.x password auth.** Verified against the real v2.4.6 binary: `opencode serve` is password-protected by default (HTTP Basic auth, user `opencode`, `www-authenticate: Basic`) and prints `server password <random>` to stdout when no password is set. The bridge neither set nor forwarded any credentials, so *every* relayed API call returned 401 — the app stayed "engine stopped", the model catalog stayed empty, and typing anything routed the user into the first-run download sheet. The bridge now generates a strong random password, pins it via `OPENCODE_PASSWORD` in the child env, health-checks with those credentials, and injects `Authorization: Basic …` into every proxied request (the app's bridge Bearer token is still stripped before forwarding).
- **Health check accepted a 401 as "healthy".** `waitHealthy` treated any status < 500 as ready, so a password-rejecting server booted "healthy". Health now requires a 2xx from `/api/info` (or `/global/health`), and an immediate, clearly-worded failure on 401 (no 45 s timeout wait).
- **401 request storm (~300 req/s) in device logs.** Root cause: opencode logs each rejected request → the bridge relays the line to the app → the engine snapshot re-emits → the ViewModel auto-connected again on every emission → another 401 → repeat at HTTP roundtrip speed. Two guards: the auto-connect now fires only on real engine state transitions (url/port), and all automatic connect attempts use exponential backoff (1 s → 30 s) with a single scheduled retry chain.
- **Typing a message yanked the user to the download/setup sheet.** `sendPrompt()` opened the first-run setup overlay whenever the engine wasn't connected. It now keeps the draft in the composer, triggers a reconnect (or boots the engine when stopped) and stays in the chat; the setup sheet remains reachable deliberately via the banner and Settings.
- **Remote OpenCode servers could never authenticate.** Settings now has a server-password field (Basic auth, user `opencode`); the API + SSE clients send Basic credentials for remote endpoints and keep the bridge Bearer token for the local engine.

### Added
- **Agent questions / forms (web + desktop UI parity):** OpenCode's `question` tool renders as an "OpenCode is asking you" card supporting all Form.Field types — text/number/integer inputs with validation and placeholders, boolean switches, single-select and multi-select option chips with defaults, and external-link fields. Answers submit via `POST /api/session/:id/form/:formID/reply` with correct JSON types; pending forms are fetched at connect (`GET /api/form`) and update live via `form.created` / `form.replied` / `form.cancelled` SSE events.
- **Slash commands (TUI/web parity):** Typing `/` in the composer opens a filtered command palette from `GET /api/command`; sending `/name args` runs the command through `POST /api/session/:id/command` in the active session.
- **Compact & fork session actions:** Drawer actions on the active conversation queue a compaction (`POST /api/session/:id/compact`) or fork the session history into a new conversation (`POST /api/session/:id/fork`), matching the web UI.
- **Original tribute launcher icon:** New from-scratch "terminal block" glyph (corner brackets + emerald prompt chevron + cursor on `#0A0C10`) as a crisp adaptive-icon vector (also used for themed/monochrome icons), with regenerated legacy mipmap PNGs.

### Verified
- All client-facing endpoints re-verified live against a real `opencode serve` v2.4.6 (`/api/info`, `/api/model`, `/api/model/default`, `/api/provider`, `/api/agent`, `/api/session*`, `/api/command`, `/api/form`, `/api/permission/request`, `/api/credential`, SSE `/api/event`) — every one answers 200 with Basic auth and 401 without.
- New bridge unit tests: 401 must fail the boot fast and never publish running state, `OPENCODE_PASSWORD` must be pinned in the child env, and the proxy must strip the bridge Bearer token and inject exactly the pinned Basic credentials (verified by a recording upstream).

## [4.0.1] - 2026-12-09

### Fixed
- **Engine never booted: `opencode serve` rejected `--log-level INFO`.** The Go bridge spawned the native OpenCode server with an uppercase log level, but the OpenCode 2.4.x CLI only accepts `all|trace|debug|info|warn|warning|error|fatal|none` (lowercase) and exited instantly with `Invalid value for flag --log-level`. The bridge now passes a lowercase `info` level via a pinned, unit-tested `buildServeArgs()` flag contract.
- **False "OpenCode ready" state.** The bridge published `running=true` + port to `/api/bridge/health` the moment the child process spawned — before any health check — so the app's boot poll caught the dying window and declared `Bridge + OpenCode (:port) ready` for a dead engine. Server state is now published only after `/api/info` (or `/global/health`) answers, and a failed boot leaves `running=false, port=0` with the real error in `lastError`.
- **Spawn-storm log flooding.** Every chat API request hitting the relay while the engine was down triggered another doomed `opencode serve` child (repeated CLI help + error blocks in device logs, wasted CPU). The relay now throttles automatic re-spawns to one attempt per 3 s after a failure (explicit `/api/bridge/opencode/start` stays unrestricted).
- **Orphaned engine processes.** A failed or aborted boot could leak the spawned child: failure paths now kill and reap the child directly, and `Stop()`/`Restart()` during the boot window aborts the in-flight start instead of racing it. The `--version` probe budget was tightened (12 s → 4 s) so the whole boot stays inside the app's 50 s timeout.
- **Regression tests added** (`pkg/opencode/manager_test.go`): flag contract pinned against the real CLI enum, failed boot must not publish running state, healthy boot must publish a live serving port (verified over HTTP) and stop cleanly, and a cancelled boot must kill the child promptly.

## [4.0.0] - 2026-12-09

### Changed
- **Complete "Deep Dark Studio" UI redesign:** Replaced the v2.1.0 midnight-cobalt chat with a near-black studio canvas (`#0A0C10`), emerald accent (`#34D9A6`), sharper corner language, and emerald-glass user bubbles. Both dark and light palettes rebuilt around the same emerald identity; Dark / Light / System toggle preserved.
- **Full agent detail in chat:** Every tool run now renders as a rich, expandable card (tool icon, live status chip, input summary, pretty-printed JSON input, real output block, error block, duration) with copy buttons on every block. Diff cards color added/removed lines. Reasoning ("Thinking") cards show thought duration and expand inline.
- **Kotlin namespace renamed** from the placeholder `com.example` to `dev.ocodex` across all sources, tests and the Gradle namespace (applicationId stays `dev.ocodex`).

### Added
- **Files tool panel (slide-over):** Workspace file browser with folder navigation, new file / new folder creation, rename & delete, debounced name + content search, and a full mono-font code editor with save, dirty indicator, truncation and binary read-only handling.
- **Git tool panel (slide-over):** Clone repositories by URL into the workspace (`git clone --progress` with live error output), branch + dirty status chips, commit box (`git add -A` + commit), recent commits list, and colored unified working-diff viewer. Gracefully explains when git is not installed yet.
- **File & image ingest:** Attaching any file (up to 20 MB) now copies it into the active workspace under `attachments/` (auto-deduplicated names), shows it as a removable chip in the composer, references its workspace path in the prompt, and inlines text file contents in a fenced block for small text files.
- **Expanded Go Bridge (`opencodex_bridge`, v4):** New jail-resolved filesystem endpoints (`/api/bridge/fs/read|write|mkdir|delete|rename|search|upload|raw` — atomic writes, 4 MB editor cap, symlink-escape protection, binary detection) and git endpoints (`/api/bridge/git/clone|log|diff|commit` alongside the existing `status`), plus an engine log tail endpoint (`/api/bridge/opencode/logs`). Existing `files`, `exec`, `git/status` and OpenCode relay endpoints unchanged.
- **Go unit tests** for path jail (escape attempts blocked), write/read/delete roundtrip, binary detection, rename conflicts, protected-root deletion, search (name + content, `node_modules` skipped) and upload ingest.

## [3.0.0] - 2026-12-08

### Breaking Changes
- **Exact 10-Character Package ID (`dev.ocodex`):** Changed `applicationId` from `com.aistudio.opencodex.tm84kq` to `dev.ocodex` (10 ASCII bytes, matching `com.termux`) so byte-patching preserves ELF binary offsets cleanly. Existing v2.x users should uninstall v2.x before installing v3.0.0.
- **`targetSdk = 28` (`minSdk = 26`, `compileSdk = 36`):** Allows direct `execve()` of native ARM64 Bionic binaries inside `/data/data/dev.ocodex/files/usr/` on Android 10–16 without PRoot, root, or a separate Termux app (distributed via GitHub Releases / F-Droid).

### Added
- **AntiGem-Style Pure-Go Bridge (`opencodex_bridge/` → `jniLibs/arm64-v8a/libbridge.so`):**
  - Compiled statically with `GOOS=android GOARCH=arm64 CGO_ENABLED=0` (~8 MB, zero external Go dependencies), shrinking the APK from ~159 MB to ~15 MB!
  - Runs on `127.0.0.1:1244` with a random per-boot Bearer token, custom Android pure-Go DNS resolver (`pkg/androiddns`), automatic `SSL_CERT_FILE` wiring (`pkg/androidcerts`), OpenCode child process supervision + zero-buffering SSE reverse proxy (`/api/opencode/x/...` → `/api/...`), and workspace/git/exec endpoints.
  - Built-in parallel `.deb` relocator (`libbridge.so relocate-debs`) and fast directory patcher (`libbridge.so patch-prefix`) that rewrites `com.termux` → `dev.ocodex` across paths, ELF binaries, symlinks, maintainer scripts, and `md5sums`.
- **Real First-Install Termux Bootstrap & Native Bionic OpenCode Setup (`TermuxBootstrapManager` + `RuntimeSetupManager`):**
  - Downloads `bootstrap-aarch64.zip` (~31.6 MB) from `termux/termux-packages` Releases, patches `com.termux` → `dev.ocodex` byte-for-byte in memory during extraction, sets `0755` permissions, and builds all symlinks from `SYMLINKS.txt`.
  - Installs `$PREFIX/bin/patch-prefix`, `$PREFIX/libexec/ocodex/relocate-debs`, `$PREFIX/etc/apt/apt.conf.d/99-ocodex-relocate`, and the `$PREFIX/bin/dpkg` wrapper (`dpkg.real`) so future `pkg install` / `apt install` commands auto-patch automatically.
  - Downloads & SHA-256 verifies native Android Bionic **OpenCode v2.4.6** (`opencode_2.4.6_aarch64.deb`, ~67.9 MB from `bd-loser/opencode-bionic`), relocates it for `dev.ocodex`, installs it into `$PREFIX`, and starts the Go bridge + OpenCode automatically.
- **Automated Go & Robolectric Tests:** Added Go unit tests (`opencodex_bridge/pkg/relocate/relocate_test.go`) and Android Robolectric tests for 10-byte patching, bootstrap extraction, symlinks, and APT/dpkg hook generation.

## [2.1.0] - 2026-12-08

### Changed
- **Modern OpenCode AI Chat UI (`com.example.ui.chat.*`):**
  - Replaced the v2.0.0 parchment Ship's Logbook layout with a sleek midnight dark (`#0A0B0F` with subtle top radial cobalt glow) and crisp light (`#F7F8FA`) native Jetpack Compose chat interface using `Plus Jakarta Sans` and `JetBrains Mono`.
  - Added frosted `64dp` app bar with glowing-green `>_` terminal badge, interactive `model · Build/Plan` pill, slide-in Conversations & Workspace drawer (with real-time session search, workspace switcher, and Markdown transcript export), 2×2 starter prompt cards, cobalt-indigo gradient user bubbles, syntax-highlighted code blocks with 1-tap Copy, collapsible reasoning traces, expandable tool execution cards, quick-action chips, and floating `28dp` pill composer.
  - Updated the custom adaptive launcher icon to the matching glowing-green `>_` terminal emblem on deep obsidian (`#10131C`).
- **Settings & Theme Switching:** Added a 3-way Dark / Light / System theme toggle persisted across restarts, plus full access to local engine controls, live logs, remote server URL, optional provider keys, and workspace folders.

### Added
- **Real First-Install Setup & Download Flow (`RuntimeSetupManager` + `FirstRunSetupSheet`):**
  - On first launch, presents a guided **Set up & download all** sheet with live progress bars that verifies bundled ARM64 native binaries, streams fresh Mozilla CA root certificates (`curl.se/ca/cacert.pem`), downloads OpenCode's live model registry (`models.dev/api.json`), configures the private Linux userspace/workspace, boots `opencode serve`, and saves `setupCompleted = true` so subsequent launches start automatically.
  - When running an unbundled preview build without bundled ARM64 native libraries, queries the GitHub Releases API to provide a 1-tap download link for the latest full bundled ARM64 APK (~159 MB).
- **Play-Compliant File Attachment:** Added native file attachment inside the composer using `ActivityResultContracts.OpenDocument` (zero storage permissions required).
- **Expanded Engine & Setup Unit Tests:** Added Robolectric tests verifying `AppThemeMode` and `setupCompleted` persistence in `RuntimeConfigStore` and `RuntimeSetupManager.syncInitialState`.

## [2.0.0] - 2026-12-08

### Changed
- **Pure Native Android OpenCode AI Client (WebView Removed):** Replaced the v1.1.0 WebView and 4-tab studio dashboard with a 100% native Jetpack Compose client wired directly to the bundled local **OpenCode v2.4.6** HTTP + SSE engine (`127.0.0.1:4096`).
- **Concept-Driven Ship's Logbook UI (`com.example.ui.logbook.*`):**
  - Replaced the generic dark/neon multi-tab layout with one continuous archival ruled scrolling ledger (`Newsreader` display serif + `Source Sans 3` body + `IBM Plex Mono` for code excerpts only) on warm parchment (`#F5F1E6`), pressed vellum (`#EDE6D6`), deep iron-gall ink (`#1C242B`), brass ochre (`#9A6B2F`), maritime pine (`#26534C`), and signal vermilion (`#B43E2F`).
  - Added signature double-ink vertical margin rule with watch timestamps and hand-drawn compass rose empty state.
  - Added custom non-standard tactile interactions: pull-down masthead brass instrument strip, swipe-to-approve / swipe-to-decline permission slips, long-press tool inspection reveals, and a content-responsive parchment composer.
  - Updated custom adaptive launcher icon to match the brass-and-ink compass-rose bookplate emblem.

### Added
- **Direct OpenCode v2.4.6 Protocol Layer (`com.example.opencode.*`):**
  - `OpenCodeApiClient`: Direct calls to `/api/info`, `/api/session`, `/api/session/:id/message`, `/api/session/:id/prompt`, `/api/session/:id/agent`, `/api/session/:id/model`, `/api/session/:id/interrupt`, `/api/session/:id/diff`, `/api/agent`, `/api/model`, `/api/model/default`, `/api/provider`, `/api/permission/request`, `/api/session/:id/permission/:reqId/reply`, and `/api/credential`.
  - `OpenCodeSseClient`: Real-time Server-Sent Events streaming from `/api/event` for live text deltas, working notes, tool runs, session status, and permission requests.
  - **Login-Free Free Models First:** Models sheet highlights OpenCode's built-in login-free Free models at the top with zero login requirement, alongside optional provider API keys via `/api/credential`.
  - **App-Private Workspace Management:** Switch and create project folders directly inside the app's private workspace (`/files/home/workspace`).
- **OpenCode Protocol Unit Tests (`OpenCodeProtocolParserTest.kt`):** Automated verification for v2.4.6 model free-tier detection, sessions, assistant/tool parts, permissions, and SSE event parsing.

## [1.1.0] - 2026-12-08

### Added
- **Standalone Bundled ARM64 OpenCode Engine** (`scripts/fetch_opencode_runtime.sh`): GitHub Actions fetches, SHA-256 verifies, caches, and bundles official `anomalyco/opencode` (`v2.4.6` `linux-arm64-musl`), Alpine `v3.21` `ld-musl-aarch64.so.1`, `libstdc++`, `libgcc_s`, `ripgrep` (`16.0.0`), `busybox-static`, `git` + its full musl shared library closure, and CA root certificates directly into every ARM64 Debug and Release APK (`jniLibs/arm64-v8a/`).
- **Zero-PRoot, Zero-Termux Native Execution Runtime** (`com.example.engine.*`):
  - `LocalNetworkProxy`: Loopback `127.0.0.1` HTTP `CONNECT` DNS proxy routing musl binary network calls through Android's native `netd` stack without `/etc/resolv.conf` or root.
  - `RuntimeEnvironment`: SELinux W^X-compliant symlinked musl library loader (`<home>/lib -> nativeLibraryDir`), CA cert extraction (`cacert.pem` + `AndroidCAStore` fallback), workspace git auto-initialization, and `opencode.json` management.
  - `OpenCodeEngineManager` & `OpenCodeForegroundService`: Background `opencode serve --hostname 127.0.0.1 --port 4096` daemon with health monitoring, WakeLock, live log streaming, and notification controls.

## [1.0.0] - 2026-12-08

### Added
- Initialized **OpencodeX** Android project structure (Kotlin, Jetpack Compose, Material 3, Gradle 9.3.1, Compile SDK 36.1), CI/CD workflows, versioning, and `opencodex-memory` continuity branch.
