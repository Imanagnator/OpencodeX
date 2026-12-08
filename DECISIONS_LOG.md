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
