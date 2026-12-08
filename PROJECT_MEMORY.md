# OpencodeX — Project Memory

## Identity
- **App Name:** OpencodeX
- **Owner / Maintainer:** Tamal Mitra (`Imanagnator/OpencodeX`)
- **Application ID:** `dev.ocodex` (exact 10 ASCII characters matching `com.termux` for offset-safe ELF relocation; `namespace = "com.example"`)
- **SDK Targets:** `minSdk = 26`, `targetSdk = 28` (allows native `execve()` in app `files/` without PRoot/root; distributed via GitHub Releases / F-Droid), `compileSdk = 36`
- **Current Release:** `v3.0.0` (`versionCode = 5`, main HEAD `dfc51d6`, tag `v3.0.0`)
- **Engine Architecture (Path B — AntiGem-Style):**
  - Lean APK (~15–20 MB) bundling pure-Go static Android ARM64 bridge (`opencodex_bridge/` -> `jniLibs/arm64-v8a/libbridge.so`, `GOOS=android GOARCH=arm64 CGO_ENABLED=0`) listening on `127.0.0.1:1244` with per-boot random Bearer auth token.
  - First-launch setup downloads official `termux/termux-packages` `bootstrap-aarch64.zip` (~31.6 MB), 10-byte-patches `com.termux` -> `dev.ocodex` in memory during extraction into `/data/data/dev.ocodex/files/usr`, installs APT/dpkg auto-relocation hooks (`patch-prefix`, `relocate-debs`, `99-ocodex-relocate`, `dpkg` wrapper + `dpkg.real`), and downloads + SHA-256 verifies native Android Bionic OpenCode `v2.4.6` (`opencode_2.4.6_aarch64.deb`, ~67.9 MB from `bd-loser/opencode-bionic`).

## Core Architecture
- **Pure-Go Android Bridge (`opencodex_bridge/`):**
  - `pkg/androiddns` & `pkg/androidcerts`: Custom pure-Go DNS resolver reading `$PREFIX/etc/resolv.conf` (`8.8.8.8`/`1.1.1.1` fallback) + auto `SSL_CERT_FILE=$PREFIX/etc/tls/cert.pem`, with `!android` stubs for host unit tests.
  - `pkg/relocate`: Built-in `relocate-debs` (rewrites `.deb` `ar` + `data.tar.*`/`control.tar.*` & recomputes `md5sums`, skipping zip/jar/apk CRCs) and `patch-prefix` (atomic directory + symlink patcher skipping `$HOME`).
  - `pkg/opencode`: Launches native Bionic `$PREFIX/bin/opencode serve` on ephemeral loopback port, health probes, rolling logs, and zero-buffering SSE `httputil.ReverseProxy` (`/api/opencode/x/...` -> `/api/...`).
  - `pkg/workspace`: Authenticated `/api/bridge/files`, `/api/bridge/exec`, `/api/bridge/git/status`.
- **Android Bootstrap & Engine Layer (`com.example.engine.*`):**
  - `TermuxBootstrapManager`: In-memory 10-byte `com.termux` -> `dev.ocodex` extractor, `0755` chmod, `SYMLINKS.txt` creation, `resolv.conf`, APT/dpkg hook installer, and native Bionic `.deb` installer.
  - `RuntimeSetupManager`: 5-step first-install downloader (`verify_bridge`, `download_bootstrap`, `install_apt_hooks`, `download_opencode_bionic`, `boot_engine`) with live MB/percentage progress.
  - `OpenCodeEngineManager` & `OpenCodeForegroundService`: Generates random 24-byte hex Bearer token, boots `libbridge.so serve --port=1244`, monitors bridge + OpenCode child readiness.
- **Pure Native OpenCode Client & Chat UI (`com.example.opencode.*`, `com.example.ui.chat.*`):**
  - Authenticated REST + SSE client (`Authorization: Bearer <token>`, `/api/opencode/x/...` local bridge prefix or `/api/...` remote server).
  - Sleek midnight dark (`#0A0B0F` + cobalt glow) & crisp light (`#F7F8FA`) UI, login-free Free models prioritized, Build/Plan agents, diffs, permission approvals, private workspace switcher, `OpenDocument` file attach, and Markdown export.

## Key Constraints & Guardrails
- `applicationId` MUST stay exactly 10 ASCII characters (`dev.ocodex`) and `targetSdk = 28` for native Termux bootstrap relocation and `execve()` in `files/usr`.
- Preserve OpenCode's **login-free Free models** at the top of the model selector.
- Never commit PATs, keystores, `.aistudio/`, `jniLibs/`, `bridge-manifest.json`, or `public/assets/aistudio/`.
- Deterministic signing only (never generate random keys).
