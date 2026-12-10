# OpencodeX — Project Memory

## Identity
- **App Name:** OpencodeX
- **Owner / Maintainer:** Tamal Mitra (`Imanagnator/OpencodeX`)
- **Application ID & Namespace:** `dev.ocodex` (exact 10 ASCII characters matching `com.termux` for offset-safe ELF relocation; Kotlin namespace renamed from `com.example` to `dev.ocodex` in v4.0.0)
- **SDK Targets:** `minSdk = 26`, `targetSdk = 28` (allows native `execve()` in app `files/` without PRoot/root; distributed via GitHub Releases / F-Droid), `compileSdk = 36`
- **Current Release:** `v4.5.2` (`versionCode = 16`, main HEAD `016a301`, tag `v4.5.2`)
- **Engine Architecture (Path B — AntiGem-Style):**
  - Lean APK (~15–20 MB) bundling pure-Go static Android ARM64 bridge (`opencodex_bridge/` -> `jniLibs/arm64-v8a/libbridge.so`, `GOOS=android GOARCH=arm64 CGO_ENABLED=0`) listening on `127.0.0.1:1244` with per-boot random Bearer auth token.
  - First-launch setup downloads official `termux/termux-packages` `bootstrap-aarch64.zip` (~31.6 MB), 10-byte-patches `com.termux` -> `dev.ocodex` in memory during extraction into `/data/data/dev.ocodex/files/usr`, installs APT/dpkg auto-relocation hooks (`patch-prefix`, `relocate-debs`, `99-ocodex-relocate`, `dpkg` wrapper + `dpkg.real`), and downloads + SHA-256 verifies native Android Bionic OpenCode `v2.4.6` (`opencode_2.4.6_aarch64.deb`, ~67.9 MB from `bd-loser/opencode-bionic`).

## Core Architecture
- **Pure-Go Android Bridge (`opencodex_bridge/`):**
  - `pkg/androiddns` & `pkg/androidcerts`: Custom pure-Go DNS resolver reading `$PREFIX/etc/resolv.conf` (`8.8.8.8`/`1.1.1.1` fallback) + auto `SSL_CERT_FILE=$PREFIX/etc/tls/cert.pem`, with `!android` stubs for host unit tests.
  - `pkg/relocate`: Built-in `relocate-debs` (rewrites `.deb` `ar` + `data.tar.*`/`control.tar.*` & recomputes `md5sums`, skipping zip/jar/apk CRCs) and `patch-prefix` (atomic directory + symlink patcher skipping `$HOME`).
  - `pkg/opencode`: Launches native Bionic `$PREFIX/bin/opencode serve` on ephemeral loopback port, health probes, rolling logs, and zero-buffering SSE `httputil.ReverseProxy` (`/api/opencode/x/...` -> `/api/...`). v4.0.1 hardening: `buildServeArgs()` pins the CLI flag contract (lowercase `--log-level info` — OpenCode rejects uppercase), running state is published only after `/api/info` health passes, failed/aborted boots kill + reap the child, and the relay throttles auto re-spawns to 1/3 s after a failure; contract + lifecycle covered by `pkg/opencode/manager_test.go` (4 tests).
  - `pkg/workspace`: Authenticated tool endpoints — `files`, `exec`, `git/status` (v3) plus v4 jail-resolved additions: `/api/bridge/fs/read|write|mkdir|delete|rename|search|upload|raw` (atomic writes, 4 MB editor cap, symlink-escape jail, binary detection) and `/api/bridge/git/clone|log|diff|commit`, plus `/api/bridge/opencode/logs` tail; unit-tested in `pkg/workspace/fs_ops_test.go`.
- **Android Bootstrap & Engine Layer (`dev.ocodex.engine.*`):**
  - `TermuxBootstrapManager`: In-memory 10-byte `com.termux` -> `dev.ocodex` extractor, `0755` chmod, `SYMLINKS.txt` creation, `resolv.conf`, APT/dpkg hook installer, and native Bionic `.deb` installer.
  - `RuntimeSetupManager`: 5-step first-install downloader (`verify_bridge`, `download_bootstrap`, `install_apt_hooks`, `download_opencode_bionic`, `boot_engine`) with live MB/percentage progress.
  - `OpenCodeEngineManager` & `OpenCodeForegroundService`: Generates random 24-byte hex Bearer token, boots `libbridge.so serve --port=1244`, monitors bridge + OpenCode child readiness.
- **Pure Native OpenCode Client & Chat UI (`dev.ocodex.opencode.*`, `dev.ocodex.ui.chat.*`, `dev.ocodex.ui.tools.*`):**
  - Authenticated REST + SSE client (`Authorization: Bearer <token>`, `/api/opencode/x/...` local bridge prefix or `/api/...` remote server) + `BridgeWorkspaceClient` for the bridge tool endpoints.
  - **v4.0.0 "Deep Dark Studio" UI:** near-black `#0A0C10` canvas + emerald `#34D9A6` accent, emerald-glass user bubbles, full-detail expandable tool-run cards (pretty JSON input, real output, errors, duration, copy buttons), colored diff cards, thinking-duration reasoning cards; Dark/Light/System toggle preserved.
  - **v4.0.0 Tool Panels:** slide-over Files panel (browse, name+content search, create/rename/delete, mono editor with save + binary read-only) and Git panel (clone by URL, branch/dirty chips, commit `add -A` + commit, log, colored working diff).
  - **v4.0.0 Ingest:** attachments up to 20 MB copied into `attachments/` in the active workspace (deduplicated names), removable composer chips, text files inlined in fenced blocks.
  - Authenticated REST + SSE client (`Authorization: Bearer <token>`, `/api/opencode/x/...` local bridge prefix or `/api/...` remote server).
  - Sleek midnight dark (`#0A0B0F` + cobalt glow) & crisp light (`#F7F8FA`) UI, login-free Free models prioritized, Build/Plan agents, diffs, permission approvals, private workspace switcher, `OpenDocument` file attach, and Markdown export.

## Key Constraints & Guardrails
- `applicationId` MUST stay exactly 10 ASCII characters (`dev.ocodex`) and `targetSdk = 28` for native Termux bootstrap relocation and `execve()` in `files/usr`.
- Preserve OpenCode's **login-free Free models** at the top of the model selector.
- Never commit PATs, keystores, `.aistudio/`, `jniLibs/`, `bridge-manifest.json`, or `public/assets/aistudio/`.
- Deterministic signing only (never generate random keys).

## v4.1.0–v4.5.0 Evolution Summary
- **v4.1.0–v4.3.0:** Added `opencode-pty` setup step, one-time 5-page onboarding tour, 9 well-known BYOAK provider keys + custom `opencode.json` providers, single-flight engine boot lock (eliminating dual-bridge race), chronological chat thread normalization, real full-exit sequence (`stopEngine` + service stop + `exitProcess(0)`), and official in-app robot artwork.
- **v4.4.0:** Upgraded BYOAK into a full on-device Claude-Code-style agent harness behind `libbridge.so` (`POST /api/bridge/harness/run`, native Anthropic Messages + OpenAI-compatible tool loops, up to 4 concurrent agent profiles, 12-key rotating pools on 429/auth errors, dynamic model fetching, fast bridge-only runtime).
- **v4.5.0 (Current):**
  - **Max AI Dark Gray & White Default Theme + 5-Theme Picker:** Matte dark gray (`#141414` / `#1B1B1B` / `#232323`) & pure white (`#FFFFFF`) default palette (`AppThemeMode.DARK`), plus user-selectable `Light`, `Pure Black (AMOLED)`, `Emerald Studio`, and `System`.
  - **Uploaded OpenCode & BYOAK Icons + Upper-Mid Logo Toggle Switch:** Added `drawable-nodpi/ic_agent_opencode.png` and `ic_agent_byoak.png`; removed logo from in front of `OpencodeX` on the left and placed an interactive two-icon pill switch in the upper-mid center of the chat header toggling between OpenCode and BYOAK Harness Agent.
  - **Strict Three-State Connection Indicator (`ConnectionStatus.kt`):** Green = Connected, Yellow = Connecting, Red = Disconnected across top bar, engine status card, and App Settings.
  - **Separated Two-Pane Settings Windows (`ui/settings/`):** Full-screen split layout with left active window (header showing selected section + independent scroll pane) and right vertical category rail (`App Settings`, `OpenCode`, `Harness BYOAK`, cleanly extensible for future dedicated windows).
- **v4.5.2 (Current):** Made Settings right vertical rail icon-only (`64dp` wide, `96dp` tall boxes with `38dp` centered icons), strictly separated OpenCode settings (engine, remote server, server credentials, engine logs) from BYOAK Harness settings (bridge status, 4-agent harness, 12-key pools, BYOAK direct chat, BYOAK provider keys & custom endpoints), and replaced every remaining legacy split black/white logo (`TerminalBrandBadge`, `OnboardingTour`, `ic_launcher_full.png`, `ic_launcher_background.xml`, and all `mipmap-*/ic_launcher*.png`).
