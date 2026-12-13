# OpencodeX

[![Android CI](https://github.com/Imanagnator/OpencodeX/actions/workflows/android-ci.yml/badge.svg)](https://github.com/Imanagnator/OpencodeX/actions/workflows/android-ci.yml)
[![Release Build](https://github.com/Imanagnator/OpencodeX/actions/workflows/release.yml/badge.svg)](https://github.com/Imanagnator/OpencodeX/actions/workflows/release.yml)
[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](LICENSE)

**OpencodeX** (`dev.ocodex`) is an independent, unofficial Pure Native Android app that runs **native Android Bionic OpenCode v2.4.6** behind a local **Go Bridge (`libbridge.so` on `127.0.0.1:1244`)** inside a relocated Termux Linux userspace — **zero PC, zero Termux app, zero PRoot, zero root, and zero WebView required**. Built with Kotlin, Jetpack Compose, Go, and Material Design 3, created and maintained by **Tamal Mitra**.

---

## Key Highlights

- **AntiGem-Style Path B Go Bridge (`opencodex_bridge/` → `jniLibs/arm64-v8a/libbridge.so`)**: Static pure-Go ARM64 binary (`GOOS=android GOARCH=arm64 CGO_ENABLED=0`, ~8 MB) extracted automatically by Android, running on `127.0.0.1:1244` with a random per-boot Bearer token, custom Android DNS/TLS support, zero-buffering SSE reverse proxy (`/api/opencode/x/...`), workspace/git/shell APIs, and a built-in `.deb` relocator (`relocate-debs` / `patch-prefix`).
- **Exact 10-Byte Package Relocation (`dev.ocodex`) + `targetSdk = 28`**: Swaps `com.termux` → `dev.ocodex` byte-for-byte without shifting ELF binary offsets, allowing native `execve()` inside `/data/data/dev.ocodex/files/usr/` on Android 10–16 (distributed via GitHub Releases / F-Droid).
- **Real First-Install Setup & Download (`TermuxBootstrapManager` + `RuntimeSetupManager`)**: Lean ~21 MB APK! On first launch, downloads & patches Termux `bootstrap-aarch64.zip` (~32 MB), installs APT/dpkg auto-patching hooks (`99-ocodex-relocate` + `dpkg` wrapper, self-healing on every engine boot), downloads & SHA-256 verifies native Android Bionic **OpenCode v2.4.6** (`bd-loser/opencode-bionic`, ~68 MB), and boots the Go Bridge + OpenCode automatically.
- **OpenCode Login-Free System Preserved**: Highlights OpenCode's built-in **Free models (no login or API key needed)** right at the top of the model picker, with optional provider API keys via `/api/credential`.
- **Modern Dark & Light Chat UI (`dev.ocodex.ui.chat.*`)**: Built with `Plus Jakarta Sans` + `JetBrains Mono`, frosted app bar with glowing `>_` badge and interactive model/mode pill, slide-in Conversations & Workspace drawer (with search & Markdown export), starter cards, syntax-highlighted code blocks with Copy, full-detail expandable tool-run cards (pretty JSON input, real output, errors, duration), colored diff cards, Play-compliant `OpenDocument` file/image ingest (files are copied into the workspace), and Dark/Light/System theme toggle.
- **Workspace Tool Panels (v4)**: Slide-over **Files** panel (browse, search names & contents, create/rename/delete, mono-font code editor with save) and **Git** panel (clone by URL, branch/dirty status, commit, recent commits, colored working diff) — both served by the jail-resolved Go Bridge filesystem/git endpoints (`/api/bridge/fs/*`, `/api/bridge/git/*`, `/api/bridge/opencode/logs`).
- **Deterministic Signing (No Random Keys)**:
  - **Debug APKs** always sign with the consistent project debug keystore (`debug.keystore.base64`).
  - **Release APKs** always sign with your single persistent upload keystore (`upload` alias) stored securely in GitHub Actions Secrets — never generated randomly.
- **Single-Source Versioning**: App version numbers (`versionName` & `versionCode`) are managed centrally in [`version.properties`](version.properties).

---

## Project Structure

```text
OpencodeX/
├── .github/
│   └── workflows/
│       ├── android-ci.yml      # Go bridge tests + Android unit tests + ARM64 APK builds
│       └── release.yml         # Automated GitHub Release publishing on v* tags
├── opencodex_bridge/           # Pure-Go Android ARM64 bridge (:1244) + relocate-debs/patch-prefix
├── scripts/
│   └── build_bridge.sh         # Tests & cross-compiles libbridge.so into jniLibs/arm64-v8a/
├── app/
│   ├── src/main/java/dev/ocodex/
│   │   ├── engine/             # TermuxBootstrapManager, RuntimeEnvironment, RuntimeSetupManager, EngineManager
│   │   ├── opencode/           # Native OpenCode v2.4.6 REST API + SSE client + bridge workspace client
│   │   ├── ui/chat/            # Deep Dark Studio chat UI, ViewModel, drawer & setup/settings sheets
│   │   └── ui/tools/           # Files & Git slide-over tool panels (browser/editor, clone/log/diff/commit)
│   └── build.gradle.kts        # dev.ocodex (10 chars), targetSdk = 28, compileSdk = 36
├── docs/
│   ├── KEYSTORE_SETUP.md       # First-time persistent release keystore setup guide
│   └── VERSIONING.md           # Semantic versioning & release workflow guide
├── version.properties          # Single source of truth for versionName & versionCode
├── NOTICE                      # Copyright, mandatory attribution & trademark notice (Tamal Mitra)
└── LICENSE                     # GNU AGPL-3.0-or-later License (Tamal Mitra)
```

---

## Getting Started

### Prerequisites

- **JDK 21** (Temurin recommended)
- **Android SDK** (Compile SDK 36.1, Min SDK 24; **targetSdk stays 28 by design** — it is required for the native `execve()` runtime; distribution is GitHub Releases / F-Droid, not Play)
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

## Author, Copyright & License

Created and maintained by **Tamal Mitra**.  
Copyright © 2026 **Tamal Mitra**. All rights reserved.

OpencodeX is licensed under the **[GNU Affero General Public License v3.0 (AGPL-3.0-or-later)](LICENSE)** with mandatory attribution and trademark terms documented in **[NOTICE](NOTICE)**:
- **Attribution Required:** You must keep all copyright notices (`Copyright © 2026 Tamal Mitra`), `LICENSE`, and `NOTICE` intact in every copy, fork, APK, or deployment.
- **Strong Copyleft:** Modified versions and derivative works (including network/cloud deployments) must remain open-source under GNU AGPL-3.0 with full corresponding source code.
- **Brand Protection:** The **OpencodeX** name, `dev.ocodex` package ID, and custom icons remain the property of Tamal Mitra; forks must rebrand and credit the original project.
