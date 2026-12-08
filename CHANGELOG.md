# Changelog

All notable changes to **OpencodeX** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Planned
- File attachment picker inside the parchment composer (`ActivityResultContracts.PickVisualMedia`).
- Exportable session transcript snapshots.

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
