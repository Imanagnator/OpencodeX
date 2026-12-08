# OpencodeX — Project Memory

## Identity
- **App Name:** OpencodeX
- **Owner / Maintainer:** Tamal Mitra (`Imanagnator/OpencodeX`)
- **Application ID:** `com.aistudio.opencodex.rmvkwq` (namespace `com.example`)
- **Current Release:** `v2.1.0` (`versionCode = 4`, main HEAD `94d6b1a`, tag `v2.1.0`)
- **Bundled Native Engine:** Official `anomalyco/opencode` `v2.4.6` (`linux-arm64-musl`) + Alpine `v3.21` musl loader/C++ runtime + `ripgrep 16.0.0` + `busybox-static` + native ARM64 `git` + Mozilla CA certs (`cacert.pem`).

## Core Architecture
- **Pure Native Android Client (`com.example.opencode.*`):** Zero WebView. Talks directly to local `opencode serve` (`127.0.0.1:4096`) over verified v2.4.6 REST endpoints (`/api/info`, `/api/session`, `/api/session/:id/prompt`, `/api/model`, `/api/agent`, `/api/permission/request`, `/api/credential`, `/api/session/:id/diff`) and real-time SSE (`/api/event`).
- **Zero-PRoot Runtime (`com.example.engine.*`):**
  - `LocalNetworkProxy`: In-app loopback HTTP `CONNECT` proxy resolving DNS via Android `netd`.
  - `RuntimeEnvironment`: SELinux W^X-safe symlinks (`<home>/lib -> nativeLibraryDir`), null-safe `nativeLibDir`, CA certs, git config, workspace init, and `opencode.json` validator.
  - `RuntimeSetupManager`: Real first-install 5-step setup & downloader (verifies bundled ARM64 binaries, streams fresh `curl.se/ca/cacert.pem` and `models.dev/api.json` with live progress, prepares workspace, boots local OpenCode server, persists `setupCompleted = true`, and queries GitHub Releases API to link the full bundled ARM64 APK if running an unbundled preview APK).
  - `OpenCodeEngineManager` & `OpenCodeForegroundService`: Background server lifecycle, live logs, WakeLock, and notification controls.
- **Modern Dark & Light OpenCode Chat UI (`com.example.ui.chat.*`):**
  - Sleek midnight dark (`#0A0B0F` + top radial cobalt glow) and crisp light (`#F7F8FA`) theme with 3-way Dark / Light / System switcher persisted in `RuntimeConfigStore`.
  - Bundled `Plus Jakarta Sans` & `JetBrains Mono` typography; glowing-green `>_` terminal launcher icon on `#10131C`.
  - Frosted `64dp` app bar with `>_` badge and interactive `model · Build/Plan` pill, slide-in Conversations & Workspace drawer (with real-time search & Markdown export), 2x2 starter prompt cards, cobalt-indigo gradient user bubbles, syntax-highlighted code blocks + 1-tap Copy, collapsible reasoning traces, expandable tool runs, quick-action chips, and floating `28dp` pill composer with Play-compliant `OpenDocument` file attach.

## Key Constraints & Guardrails
- Preserve OpenCode's **login-free Free models** at the top of the model selector.
- Never download or execute ELF binaries at runtime in app data storage (blocked by Android 10-16 SELinux W^X and Google Play DCL policy) — native binaries stay bundled via GitHub Actions `fetch_opencode_runtime.sh`.
- Never commit PATs, keystores, `.aistudio/`, `jniLibs/`, or `public/assets/aistudio/`.
- Deterministic signing only (never generate random keys).
