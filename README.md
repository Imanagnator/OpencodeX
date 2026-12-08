# OpencodeX

[![Android CI](https://github.com/Imanagnator/OpencodeX/actions/workflows/android-ci.yml/badge.svg)](https://github.com/Imanagnator/OpencodeX/actions/workflows/android-ci.yml)
[![Release Build](https://github.com/Imanagnator/OpencodeX/actions/workflows/release.yml/badge.svg)](https://github.com/Imanagnator/OpencodeX/actions/workflows/release.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**OpencodeX** is an independent, unofficial Pure Native Android app that bundles the real **OpenCode v2.4.6** ARM64 AI coding agent directly inside a single APK — **no PC, no Termux, no PRoot, no root, and no WebView required**. Built with Kotlin, Jetpack Compose, and Material Design 3, maintained by **Tamal Mitra**.

---

## Key Highlights

- **Pure Native OpenCode AI Client (`com.example.opencode.*`)**: Talks directly to the bundled local **OpenCode v2.4.6** HTTP + SSE server (`127.0.0.1:4096`) for sessions, live streaming replies, Build/Plan agents, inline tool runs, file diffs, and swipeable permission approvals.
- **OpenCode Login-Free System Preserved**: Highlights OpenCode's built-in **Free models (no login or API key needed)** right at the top of the model picker, with optional provider API keys via `/api/credential`.
- **Archival Ship's Logbook UI (`com.example.ui.logbook.*`)**: Designed as one continuous ruled scrolling ledger (`Newsreader` + `Source Sans 3` + `IBM Plex Mono` for code excerpts) with contextual folio sheets, pull-down brass instrument strip, swipe-to-approve permission slips, long-press tool inspection, and content-responsive composer.
- **Real Bundled ARM64 OpenCode Engine**: GitHub Actions automatically fetches, SHA-256 verifies, and packs native `arm64-v8a` binaries into every APK (`scripts/fetch_opencode_runtime.sh`):
  - `libopencode_bin.so` — Official `anomalyco/opencode` (`v2.4.6` `linux-arm64-musl`)
  - `libld_musl.so`, `libstdcxx.so`, `libgcc_s.so` — Alpine `v3.21` `aarch64` musl dynamic loader & C++ runtime
  - `librg.so` — `ripgrep` `16.0.0` static ARM64 code search
  - `libbusybox.so` — `busybox-static` ARM64 POSIX shell & Unix coreutils
  - `libgit_bin.so` + musl shared libs — Native ARM64 `git` CLI
  - `assets/runtime/cacert.pem` — Trusted TLS CA root certificates
- **Zero-PRoot Android Execution**: Uses `useLegacyPackaging = true` + `extractNativeLibs = true` + SELinux W^X-safe library symlinks and a built-in loopback HTTP `CONNECT` DNS proxy (`LocalNetworkProxy`) so musl binaries resolve DNS cleanly through Android `netd`.
- **Deterministic Signing (No Random Keys)**:
  - **Debug APKs** always sign with the consistent project debug keystore (`debug.keystore.base64`).
  - **Release APKs** always sign with your single persistent upload keystore (`upload` alias) stored securely in GitHub Actions Secrets — never generated randomly.
- **Single-Source Versioning**: App version numbers (`versionName` & `versionCode`) are managed centrally in [`version.properties`](version.properties).

---

## Project Structure

```text
OpencodeX/
├── .github/
│   ├── ISSUE_TEMPLATE/         # Bug report & feature request templates
│   ├── PULL_REQUEST_TEMPLATE.md
│   └── workflows/
│       ├── android-ci.yml      # Tests + Bundled ARM64 Debug & Release APK builds
│       └── release.yml         # Automated GitHub Release publishing on v* tags
├── scripts/
│   └── fetch_opencode_runtime.sh # SHA-256 verified ARM64 native engine bundler
├── app/
│   ├── src/main/java/com/example/
│   │   ├── engine/             # LocalNetworkProxy, RuntimeEnvironment, EngineManager, ForegroundService
│   │   ├── opencode/           # Native OpenCode v2.4.6 REST API client, SSE event stream, JSON parser
│   │   └── ui/                 # Archival Ship's Logbook theme, ViewModel, ledger & contextual sheets
│   └── build.gradle.kts        # App module Gradle config (reads version.properties, preserves Bun binary)
├── docs/
│   ├── KEYSTORE_SETUP.md       # First-time persistent release keystore setup guide
│   └── VERSIONING.md           # Semantic versioning & release workflow guide
├── version.properties          # Single source of truth for versionName & versionCode
└── LICENSE                     # MIT License (Tamal Mitra)
```

---

## Getting Started

### Prerequisites

- **JDK 21** (Temurin recommended)
- **Android SDK** (Compile SDK 36.1, Min SDK 24, Target SDK 36)
- **Git**

### Building Locally

1. **Clone the repository**
   ```bash
   git clone https://github.com/Imanagnator/OpencodeX.git
   cd OpencodeX
   ```

2. **Prepare the consistent Debug keystore**
   ```bash
   base64 --decode debug.keystore.base64 > debug.keystore
   ```

3. **Build the Debug APK**
   ```bash
   ./gradlew assembleDebug
   ```
   Output: `app/build/outputs/apk/debug/app-debug.apk`

4. **Build the Signed Release APK**
   Follow the one-time setup in [`docs/KEYSTORE_SETUP.md`](docs/KEYSTORE_SETUP.md), then run:
   ```bash
   KEYSTORE_PATH="$(pwd)/my-upload-key.jks" \
   STORE_PASSWORD="your-store-password" \
   KEY_PASSWORD="your-key-password" \
   ./gradlew assembleRelease
   ```
   Output: `app/build/outputs/apk/release/app-release.apk`

5. **Run Unit Tests**
   ```bash
   ./gradlew testDebugUnitTest
   ```

---

## Automated APK Downloads (GitHub Actions)

Every push to `main` runs the **Android CI** workflow:
1. Open the **Actions** tab on GitHub.
2. Click the latest workflow run.
3. Under **Artifacts**, download:
   - `OpencodeX-v<version>-debug-apk` (always available immediately)
   - `OpencodeX-v<version>-release-apk` (available once the 3 keystore secrets are added)

To publish a formal GitHub Release with attached Debug & Release APKs and SHA-256 checksums, push a version tag (e.g., `v1.0.0`) or run the **Release Build** workflow manually from the **Actions** tab. See [`docs/VERSIONING.md`](docs/VERSIONING.md).

---

## Documentation

- [First-Time Keystore Setup Guide](docs/KEYSTORE_SETUP.md)
- [Versioning & Release Guide](docs/VERSIONING.md)
- [Changelog](CHANGELOG.md)
- [Contributing Guidelines](CONTRIBUTING.md)
- [Security Policy](SECURITY.md)
- [Code of Conduct](CODE_OF_CONDUCT.md)

---

## Author & License

Created and maintained by **Tamal Mitra**.
Licensed under the [MIT License](LICENSE).
