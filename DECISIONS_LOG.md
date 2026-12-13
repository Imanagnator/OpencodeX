# OpencodeX — Architecture Decision Records (ADRs)

## ADR-001: Isolated Orphan Branch for Project Memory (`opencodex-memory`)
- **Date:** 2026-12-08
- **Context:** The owner requested a dedicated memory store on GitHub to preserve all specs, features, and roadmap continuity without cluttering the app codebase.
- **Decision:** Store structured memory files (`PROJECT_MEMORY.md`, `FEATURE_LEDGER.json`, `ROADMAP.md`, `DECISIONS_LOG.md`) in an isolated orphan branch `opencodex-memory`, separate from `main`.
- **Security Note:** Because `Imanagnator/OpencodeX` is currently Public, this branch hides memory from casual `main` browsing but is NOT private against direct branch inspection. True secrecy requires making the repo Private (or using a separate Private repo). Zero secrets/tokens are stored here.

## ADR-002: Single-Source Versioning (`version.properties`)
- **Date:** 2026-12-08
- **Context:** Both Gradle (`app/build.gradle.kts`) and GitHub Actions workflows need consistent semantic versions and strictly increasing `versionCode`.
- **Decision:** Centralize `VERSION_MAJOR`, `VERSION_MINOR`, `VERSION_PATCH`, and `VERSION_CODE` in root `version.properties`, loaded in a Gradle configuration-cache-safe way via `providers.fileContents(...)`.

## ADR-003: Deterministic Signing With Zero Random Keys
- **Date:** 2026-12-08
- **Context:** Random signing keys break Android in-place upgrades and Play Store continuity.
- **Decision:** Always decode committed `debug.keystore.base64` for Debug APKs, and strictly require Tamal Mitra's persistent `my-upload-key.jks` (`upload` alias) via GitHub Actions Secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) for Release APKs. Never fall back to generated keys.

## ADR-004: Zero-PRoot Direct musl Execution + Loopback CONNECT DNS Proxy
- **Date:** 2026-12-08
- **Context:** Running `anomalyco/opencode` (`linux-arm64-musl`) directly on Android 10–16 (`targetSdk = 36`) faces two OS barriers: SELinux W^X blocks executing/mmapping code in `files/`, and musl reads `/etc/resolv.conf` which does not exist on Android.
- **Decision:** Package all ARM64 binaries and musl shared libraries inside `jniLibs/arm64-v8a/lib*.so` with `useLegacyPackaging = true`, `extractNativeLibs = true`, and `keepDebugSymbols += setOf("**/*.so")` (preserving Bun's appended JS payload). Symlink versioned sonames from `<home>/lib/` to `nativeLibraryDir` (keeping executable inodes in `nativeLibraryDir`), and run an in-app loopback `127.0.0.1` HTTP `CONNECT` proxy (`LocalNetworkProxy`) so musl resolves DNS via Android `netd` with zero PRoot and zero root.

## ADR-005: Build-Time Binary Bundling in GitHub Actions (Not Committed to Git)
- **Date:** 2026-12-08
- **Context:** The real OpenCode ARM64 binary alone is ~251 MB — committing it directly would exceed GitHub's 100 MB file limit and bloat Git history.
- **Decision:** Keep `app/src/main/jniLibs/arm64-v8a/` git-ignored and run `scripts/fetch_opencode_runtime.sh` inside GitHub Actions (with `actions/cache@v4` on `.runtime-cache` and SHA-256 verification) so every built Debug & Release APK bundles the full native engine cleanly.

## 2026-12-08 — v2.0.0: Pure Native OpenCode Client & Ship's Logbook Redesign
- **Decision:** Remove the v1.1.0 WebView and 4-tab dark/neon "coding studio" layout completely; replace with a 100% native Jetpack Compose client communicating directly with OpenCode v2.4.6's verified `/api/*` REST and `/api/event` SSE protocol.
- **Rationale:** OpenCode is an AI coding agent (normally CLI-only), not a web IDE. Direct native protocol integration eliminates WebView overhead, preserves OpenCode's login-free Free models natively, and enables a distinctive, non-generic mobile UX ("Ship's Logbook" archival scrolling ledger with pull-down brass strip, swipeable permission slips, and long-press tool inspection).
- **Release Workflow Decision:** Updated `.github/workflows/release.yml` to always build and attach the deterministic bundled ARM64 Debug APK on `v*` tag pushes while adding the signed Release APK automatically whenever persistent keystore secrets are present — never generating a random key.
- **Security Hardening:** Added `.aistudio/` to `.gitignore` after the pre-commit secret scanner caught untracked session artifacts before any commit.

## ADR-006: Modern Dark/Light OpenCode Chat UI & First-Install Setup Downloader (v2.1.0)
- **Date:** 2026-12-08
- **Context:** The user rejected the v2.0.0 parchment Ship's Logbook aesthetic, uploaded a sleek midnight-dark/light AI chat UI reference, and requested a real first-install setup & download flow so the app prepares everything on first launch and boots automatically thereafter.
- **Decision:**
  - Replaced `ui/logbook/*` with `ui/chat/*` (`OpencodeChatScreen`, `ChatMessageComponents`, `ChatOverlays`) styled with midnight `#0A0B0F` + top radial cobalt glow, crisp `#F7F8FA` light mode, 3-way Dark/Light/System toggle, `Plus Jakarta Sans` + `JetBrains Mono`, and glowing-green `>_` terminal launcher icon.
  - Implemented `RuntimeSetupManager` to execute a real 5-step first-install setup (verify bundled ARM64 binaries, live HTTPS download of `curl.se/ca/cacert.pem` and `models.dev/api.json`, prepare Linux workspace/symlinks, boot local OpenCode server, persist `setupCompleted = true`).
  - Kept native ARM64 executables bundled inside the GitHub Actions APK (rather than runtime-downloaded) to strictly comply with Android 10-16 SELinux W^X and Google Play DCL policies; when running an unbundled preview APK, `RuntimeSetupManager` queries GitHub Releases API to provide a 1-tap full ARM64 APK download button.

## ADR-007: AntiGem-Style Path B Go Bridge, `dev.ocodex` 10-Char Relocation & Native Bionic OpenCode (v3.0.0)
- **Date:** 2026-12-08
- **Context:** Running musl-linked Linux binaries directly on Android had recurring bionic/musl compatibility friction and required bundling ~250 MB of binaries inside every APK. The user provided an explicit blueprint and requested an AntiGem-style (`antigem/antigem@standalone`) Path B architecture using `dev.ocodex`.
- **Decision:**
  - Changed `applicationId` to exact 10-character `dev.ocodex` (matching `com.termux` byte length so ELF binary offsets remain intact during in-place byte patching) and set `targetSdk = 28` (`minSdk = 26`, `compileSdk = 36`) so Android 10–16 permits native `execve()` inside `/data/data/dev.ocodex/files/usr/` (for GitHub Releases / F-Droid distribution).
  - Built a zero-external-dependency pure-Go Android ARM64 bridge (`opencodex_bridge/` -> `jniLibs/arm64-v8a/libbridge.so`, `GOOS=android GOARCH=arm64 CGO_ENABLED=0`) running on `127.0.0.1:1244` with per-boot random Bearer token auth, Android DNS/TLS fixes, zero-buffering SSE reverse proxy (`/api/opencode/x/...` -> `/api/...`), workspace/git/exec APIs, and `relocate-debs` + `patch-prefix` subcommands.
  - Replaced the ~250 MB APK payload with a lean ~15–20 MB APK whose first-launch setup (`RuntimeSetupManager` + `TermuxBootstrapManager`) downloads official `termux/termux-packages` `bootstrap-aarch64.zip` (~31.6 MB), patches `com.termux` -> `dev.ocodex` in memory, installs APT/dpkg auto-relocation hooks (`99-ocodex-relocate`, `dpkg` wrapper + `dpkg.real`), and downloads + SHA-256 verifies native Android Bionic OpenCode `v2.4.6` (`opencode_2.4.6_aarch64.deb`, ~67.9 MB from `bd-loser/opencode-bionic`).

## ADR-008: Deep Dark Studio Redesign, Tool Panels & Expanded Bridge (v4.0.0)
- **Date:** 2026-12-09
- **Context:** Tamal rejected the v2.1.0 midnight-cobalt chat as still too generic, wanted the workspace tools (files, git, attachments) actually usable from the phone, and approved via structured choice: Deep Dark Studio palette, chat + slide-over tool panels, full agent detail in chat, v4.0.0 major release, and professional `dev.ocodex` Kotlin namespace.
- **Decision:**
  - Rebuilt the palette around a near-black `#0A0C10` canvas with emerald `#34D9A6` accent and emerald-glass user bubbles; kept Plus Jakarta Sans + JetBrains Mono; sharper corner language (6–22 dp); added diff/tool tokens (`diffAdded/Removed`, `toolSurface`, `gutterText`) to `OpencodePalette` (all existing fields preserved).
  - Chat now renders full agent detail: every tool run is an expandable card with tool icon, live status, pretty-printed JSON input, real output, error blocks and duration, each with copy buttons; session diffs render per-file colored unified diffs; reasoning cards show "Thought for Xs" and expand inline.
  - Added two full-height slide-over panels: Files (browse, debounced name+content search, create/rename/delete, mono editor with dirty tracking, atomic save, binary files read-only) and Git (clone by URL into workspace, branch/dirty chips, commit with `git add -A`, recent commits, colored working diff). Both speak to new jail-resolved bridge endpoints.
  - Go Bridge v4 (`bridgeVersion = "4.0.0"`) added `/api/bridge/fs/read|write|mkdir|delete|rename|search|upload|raw` + `/api/bridge/git/clone|log|diff|commit` + `/api/bridge/opencode/logs`, all protected by the same Bearer token, all filesystem paths jail-resolved inside the app-private home with symlink-escape protection, atomic temp-file writes, 4 MB editor / 20 MB ingest caps; covered by `pkg/workspace/fs_ops_test.go` (9 tests, all passing locally and live-tested end-to-end against a real bridge process including a real GitHub clone).
  - Renamed the Kotlin namespace `com.example` → `dev.ocodex` across all sources/tests and Gradle `namespace` (applicationId unchanged — still exactly 10 chars).
  - Attachments: any file ≤20 MB is copied into `attachments/` of the active workspace with deduplicated names, shown as removable composer chips, referenced by workspace path in prompts, with small text files additionally inlined in fenced code blocks (binary-safe detection).
- **Rationale:** Chat-only clients hide what an agent actually does; surfacing real tool inputs/outputs plus giving Tamal direct files/git control makes OpencodeX a complete mobile OpenCode workstation without Termux. The bridge keeps all tool I/O inside the app-private jail so the UI can never escape the sandbox even if inputs are crafted.

## ADR-009: OpenCode Boot Reliability — CLI Flag Contract, Health-Gated Status & Spawn Throttle (v4.0.1)
- **Date:** 2026-12-09
- **Context:** Real-device log from the v4.0.0 APK showed the engine never booted: `opencode serve` rejected `--log-level "INFO"` (OpenCode 2.4.x accepts only lowercase `all|trace|debug|info|warn|warning|error|fatal|none`) and exited instantly, so every autostart attempt died with "exited before becoming healthy". Worse, the app announced `Bridge + OpenCode (:45265) ready` — the bridge published `running=true` + port to `/api/bridge/health` the moment the child spawned, before any health check, so the Kotlin boot poll caught the dying window — and afterwards every chat API request through the relay spawned another doomed child (repeated CLI help + error storms in logcat).
- **Decision:**
  - `pkg/opencode` now builds the `opencode serve` invocation through a pinned `buildServeArgs()` with a lowercase `info` log level; a unit test pins the exact flag contract against the documented CLI enum so a casing regression can never compile-pass CI again.
  - `Manager.Start` publishes `cmd`/`port`/`running` to the status surface ONLY after `/api/info` (or `/global/health`) answers; a failed boot leaves `running=false, port=0` with the real error in `lastError`, and the failure paths kill + reap the child directly (previously the kill relied on the child already being published, which could orphan processes).
  - `Stop()`/`Restart()` during the boot window abort in-flight starts via a `stopGen` generation counter instead of racing them.
  - `ServeProxy` throttles automatic re-spawns to one attempt per 3 s after a failure (explicit `/api/bridge/opencode/start` stays unrestricted), returning a clear `503 {"error":"opencode upstream is down (start throttled): …"}` to chat requests.
  - The `--version` probe budget was tightened 12 s → 4 s so the whole bridge-side boot stays inside the app's 50 s `OPENCODE_BOOT_TIMEOUT_MS`.
  - Verified by 4 new regression tests in `pkg/opencode/manager_test.go` (17 bridge tests total, all green in CI run 48168446641) plus an end-to-end smoke of the real bridge binary: healthy fake opencode → `running:true` + live port with no leaked child after bridge exit; rejecting fake opencode → exactly 1 spawn, 8/8 rapid relay requests throttled with 503, no false `running:true`.
- **Rationale:** External CLI contracts must never be hard-coded from memory — they must be pinned in code and tests; and readiness must only ever be reported after a real health probe, because a premature "ready" silently breaks every downstream feature (chat, diffs, models) while looking alive in the UI.

## ADR-010: Max AI Monochrome UI, Upper-Mid Dual-Icon Agent Switch, Traffic-Light Status & Two-Pane Separated Settings (v4.5.0)
- **Date:** 2026-12-10
- **Context:** After upgrading to v4.4.0 (BYOAK Agent Harness), Tamal uploaded four design references specifying: (1) a Max AI-inspired matte dark gray & crisp white default color theme while keeping user-selectable themes; (2) custom uploaded robot icons for OpenCode and BYOAK Harness Agent, removing the logo from in front of `OpencodeX` on the left and placing an interactive toggle switch in the upper-mid chat header; (3) strict Green = connected, Yellow = connecting, Red = disconnected status indication; and (4) dedicated separated two-pane Settings windows with a left active content window (header reflecting chosen category) and right category rail (`App Settings`, `OpenCode`, `Harness BYOAK`, cleanly extensible for future windows).
- **Decision:**
  - Updated default `AppThemeMode.DARK` tokens in `Color.kt`/`Theme.kt` to Max AI matte dark gray (`#141414` / `#1B1B1B` / `#232323`) + `#FFFFFF` accent with `onAccent = #121212`, while adding `AMOLED` and `STUDIO` alongside `LIGHT` and `SYSTEM` in a visual swatch picker inside `AppSettingsPane`.
  - Cropped and centered both uploaded icons to clean 512x512 PNGs (`ic_agent_opencode.png`, `ic_agent_byoak.png`) and built `AgentModeLogoSwitch` centered in the chat top bar to switch directly between OpenCode and BYOAK Harness Agent.
  - Added `ConnectionStatus.kt` (`resolveConnectionIndicator` + `colorFor`) so all status dots and badges strictly render Green (connected), Yellow (connecting), or Red (disconnected) across OpenCode, BYOAK Harness, and BYOAK Direct modes.
  - Modularized Settings into `ui/settings/` (`SettingsScreen`, `AppSettingsPane`, `OpenCodeSettingsPane`, `ByoakHarnessSettingsPane`) matching the two-pane sketch while preserving 100% of v4.4.0 functionality (Files/Git panels, 4 parallel harness agents, 12-key pools, dynamic models, engine controls, logs, exit).

## ADR-011: Icon-Only Taller Settings Rail, Strict OpenCode vs BYOAK Separation & Complete Logo Cleanup (v4.5.1)
- **Date:** 2026-12-10
- **Context:** After testing v4.5.0, Tamal requested three refinements: (1) make the Settings right vertical rail icon-only (removing redundant text since the left main window header already displays full title + icon) with taller boxes; (2) strictly separate OpenCode vs BYOAK settings so BYOAK API keys and custom endpoints are not mixed inside the OpenCode window; and (3) remove the old split black/white logo still visible in the Drawer header (`TerminalBrandBadge`) and legacy launcher bitmaps.
- **Decision:**
  - Slimmed Settings right rail to `64dp` width with icon-only `96dp`-tall boxes and `38dp` centered icons (with TalkBack `contentDescription` and active left accent bar), freeing `30dp` extra width for the dedicated left settings window.
  - Audited every setting and callback: kept `OpenCodeSettingsPane` strictly OpenCode-only (mode activation, local engine controls & setup, remote OpenCode server, live OpenCode server credentials, engine logs) and moved all BYOAK provider API keys and custom OpenAI-compatible BYOAK endpoints into `ByoakHarnessSettingsPane` alongside the bridge status card, 4-agent harness, 12-key pools, and BYOAK Direct Chat.
  - Replaced `TerminalBrandBadge` and `OnboardingTour` image refs with `ic_agent_opencode`, updated `ic_launcher_full.png` and `ic_launcher_background.xml` (`#141414`), and regenerated all five density folders' `ic_launcher.png` and circular `ic_launcher_round.png` from the clean uploaded OpenCode robot icon.

## ADR-012: Compact Square Settings Rail, True Backend BYOAK/OpenCode Isolation & Dedicated BYOAK Harness Logger (v4.5.2)
- **Date:** 2026-12-10
- **Context:** Real-device testing on v4.5.1 revealed three issues: (1) the `96dp`-tall right-rail icon boxes in Settings looked elongated compared to the user's square mockup; (2) BYOAK API keys added via `addProviderApiKey` were still leaking into OpenCode (registering onto the live OpenCode server and injecting `ProviderConfig.*ApiKey` env vars into OpenCode on boot, causing repeating 10-minute `401` OpenRouter model-fetch warnings in OpenCode logs and showing `openai`/`deepseek` under OpenCode server credentials); and (3) BYOAK Harness had no dedicated log console separate from OpenCode engine logs.
- **Decision:**
  - Set both the left Settings header bar and the right-rail icon tabs to `64dp` height (`64dp × 64dp` square boxes with `38dp` centered icons) so the first divider aligns pixel-flush across both panes.
  - Removed all `ProviderConfig.*ApiKey` env var injections from `RuntimeEnvironment.prepareEnvironment()`, removed `apiClient.createApiKeyCredential` and `restartLocalEngine()` from `addProviderApiKey()`, and removed `maybeApplyProviderChanges()` from `addCustomAiProvider`/`removeCustomAiProvider`. Added `removeProviderApiKey()` with masked saved-key rows in `ByoakHarnessSettingsPane`.
  - Created `ByoakHarnessLogger` (thread-safe rolling 300-entry `StateFlow<List<EngineLogEntry>>` isolated from `OpenCodeEngineManager`) wired to all BYOAK bridge, agent, key pool, model fetch, tool call/result, key rotation, and error events, rendered in its own `BYOAK harness logs` console inside BYOAK Settings with `Copy logs` and `Clear`.

- **ADR-020 (v4.6.0): opencode-pty env contract over binary patching.** The 4.5.4 'daemon hardcodes /tmp' diagnosis was incomplete: upstream unix.rs reads `OPENCODE_PTY_SOCKET_DIR` (default `/tmp`) and `XDG_STATE_HOME`. Decision: export `OPENCODE_PTY_SOCKET_DIR=$PREFIX/tmp` + `XDG_STATE_HOME` from the engine env (the daemon inherits them through OpenCode's detached spawn — no env override there), probe with the EXACT production env, key verdict markers with a probe-contract revision (`:r2`), and restore `.disabled` binaries before re-probe. Never patch/re-sign the upstream binary.
- **ADR-021 (v4.6.0): resume sidecar over blind append.** A `.part` belongs to exactly one upstream URL (`.part.url` note); 416 = finalize if the part satisfies the size contract, else reset; permanent 4xx deletes the part. Prevents corrupt cross-URL resumes (fallback release assets) and the complete-but-unrenamed 416 brick.
- **ADR-022 (v4.6.0): search defaults to hidden-included, tri-state param.** Absent `includeHidden` = include hidden dirs (fixes invisible `.github`/`.vscode`); explicit `false` = legacy skip; `.git`/`node_modules`/`build` always excluded. Kept as a request param (not a server setting) so every caller type (UI, harness agents, API) gets the same default.
- **ADR-023 (v4.6.0): pull is `--ff-only`, push fails loudly on auth.** A phone UI cannot resolve merge conflicts; a diverged pull fails with git's message instead of creating an unresolvable merge commit. Push never fakes success — HTTPS remotes need embedded credentials/askpass, SSH needs a key; `GIT_TERMINAL_PROMPT=0` prevents credential-prompt hangs the sandbox cannot answer.

## ADR-024 (v4.7.0): Scoped Control Token & Two-Mode Agent Clock (Deep Sleep vs Light Sleep)
- **Date:** 2026-12-12
- **Context:** Tamal requested (1) workspace file & ZIP downloads, (2) AI agent ability to close the app when a task completes or on user abuse, and (3) an alarm-like Agent Clock that can put the AI to sleep and wake the device + auto-dispatch a saved prompt — supporting both background local processes while switching apps and full app shutdown for Git/CI/cloud checks.
- **Decision:**
  - **Scoped `OCODEX_CONTROL_TOKEN`:** Preserved v4.5.3 P1-6 by keeping `BRIDGE_AUTH_TOKEN` scrubbed from OpenCode's env. Minted a separate per-boot `OCODEX_CONTROL_TOKEN` accepted *only* on `/api/bridge/control/request` and `/api/bridge/jobs/*`, used by `$PREFIX/bin/ocodex-ctl` (`libbridge.so ctl ...`) and documented in global `~/.config/opencode/AGENTS.md`.
  - **Two honest sleep modes:** Deep Sleep schedules `AlarmManager.setAlarmClock` and fully exits the app (`exitApplication`); Light Sleep keeps the Go bridge + detached background command running inside `OpenCodeForegroundService` while moving UI to background (`moveTaskToBack`), waking immediately on `job_completed` SSE events.
  - **Safety guardrails:** AI app-close defaults OFF in App Settings and enforces a 5-second cancellable countdown banner when enabled; autonomous Agent Clock wake chains are capped (default 3x, configurable 1x–10x); SAF `CreateDocument` exports require zero storage permissions and skip symlinks/junk directories by default.
