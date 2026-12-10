# OpencodeX Roadmap

## Completed Milestones
- **v1.0.0**: Project bootstrap, CI/CD pipelines, deterministic signing setup, `opencodex-memory` continuity branch.
- **v1.1.0**: Bundled native ARM64 OpenCode v2.4.6 runtime (`scripts/fetch_opencode_runtime.sh`), zero-PRoot SELinux W^X loader, loopback DNS proxy, foreground service.
- **v2.0.0**: Removed WebView and generic 4-tab studio dashboard; built Pure Native OpenCode v2.4.6 REST + SSE client preserving login-free Free models, private workspace management, and archival Compose UI.
- **v2.1.0**: Redesigned UI into sleek midnight dark & crisp light OpenCode AI chat interface (`Plus Jakarta Sans` + `JetBrains Mono`, glowing `>_` badge, interactive model/mode pill, slide-in Conversations & Workspace drawer with search & Markdown export, 2x2 starter cards, syntax-highlighted code blocks, `OpenDocument` file attach, 3-way theme toggle) with first-install setup flow.
- **v3.0.0**: Pivoted to AntiGem-style Path B architecture with exact 10-character `applicationId = "dev.ocodex"` and `targetSdk = 28`; built zero-dependency pure-Go ARM64 bridge (`libbridge.so`, `:1244`, Bearer token auth, Android DNS/TLS fixes, zero-buffering SSE proxy, `relocate-debs`, `patch-prefix`); implemented real first-launch Termux `bootstrap-aarch64.zip` 10-byte patcher, APT/dpkg relocation hooks, and SHA-256 verified native Android Bionic OpenCode `v2.4.6` (`bd-loser/opencode-bionic`) installer.
- **v4.0.0**: Complete "Deep Dark Studio" UI redesign (emerald identity, full-detail expandable tool-run cards, colored diff cards, thinking-duration reasoning); slide-over Files panel (browse/search/create/rename/delete + mono code editor with save) and Git panel (clone by URL, status, commit, log, working diff); 20 MB file/image ingest into workspace `attachments/` with composer chips; Go Bridge v4 jail-resolved fs/git endpoints with 9 new unit tests (path-escape blocked, atomic writes, binary detection); Kotlin namespace `com.example` → `dev.ocodex`.
- **v4.0.1**: Fixed real-device engine boot failure — bridge passed uppercase `--log-level INFO` which OpenCode 2.4.x rejects (now pinned lowercase via unit-tested `buildServeArgs()`); running state is published to `/api/bridge/health` only after a real health probe (kills the false "OpenCode ready" state); relay re-spawn storms throttled to 1/3 s; failed/aborted boots kill + reap the child (no orphans); 4 new regression tests in `pkg/opencode/manager_test.go` (17 bridge tests green).

- **v4.1.0–v4.3.0**: `opencode-pty` process daemon, one-time onboarding tour, 9 BYOAK providers, single-flight engine boot lock, chronological chat normalization, full-exit sequence, official robot artwork.
- **v4.4.0**: Full BYOAK Agent Harness (Anthropic Messages + OpenAI-compatible tool loops via `libbridge.so`, 4 parallel agent profiles, 12-key rotating pools, dynamic model fetching, fast bridge-only runtime).
- **v4.5.0**: Max AI Dark Gray & White default theme + 5-theme selector (`Dark Gray`, `Light`, `Pure Black`, `Emerald Studio`, `System`); dedicated uploaded icons for OpenCode and BYOAK Harness Agent; upper-mid header logo toggle switch between OpenCode and BYOAK Harness Agent; strict Green/Yellow/Red three-state connection indicator; separated two-pane Settings windows (`App Settings`, `OpenCode`, `Harness BYOAK` right rail + dedicated left content window).

- **v4.5.1**: Icon-only taller Settings right rail (`64dp` wide, `96dp` tall boxes), strict OpenCode vs BYOAK Settings separation (moved BYOAK provider keys & custom endpoints out of OpenCode into BYOAK Harness window), and replaced all remaining instances of the old split black/white logo across the drawer, onboarding, and launcher mipmaps.

- **v4.5.2**: Compact `64dp × 64dp` square Settings right-rail boxes aligned flush with the header bar; true backend isolation stopping BYOAK API keys from leaking into OpenCode env or credentials (eliminating stale-key 401 log spam); dedicated `ByoakHarnessLogger` + live `BYOAK harness logs` console (`Copy logs` + `Clear`) and saved BYOAK key delete controls in BYOAK Settings.

## Next Planned Milestones
- **v4.1.0**:
  - Real ARM64 device verification & tuning of `pkg install git/ripgrep/node` auto-relocation hooks and `opencode serve` startup logs.
  - Session revert/fork controls (`POST /api/session/:id/revert/stage` & commit) directly inside chat messages.
  - Interactive PTY terminal slide-over panel (Termux `terminal-emulator`/`terminal-view` libraries pointed at `$PREFIX/bin/bash`).
  - Persistent signed Release APK publication once Tamal uploads the 3 keystore secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
