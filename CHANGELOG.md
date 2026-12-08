# Changelog

All notable changes to **OpencodeX** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Planned
- Wireless ADB / Shizuku device automation bridge and MCP server manager.

## [1.1.0] - 2026-12-08

### Added
- **Standalone Bundled ARM64 OpenCode Engine** (`scripts/fetch_opencode_runtime.sh`): GitHub Actions now automatically fetches, SHA-256 verifies, caches, and bundles official `anomalyco/opencode` (`v2.4.6` `linux-arm64-musl`), Alpine `v3.21` `ld-musl-aarch64.so.1`, `libstdc++`, `libgcc_s`, `ripgrep` (`16.0.0`), `busybox-static`, `git` + its full musl shared library closure, and CA root certificates directly into every ARM64 Debug and Release APK (`jniLibs/arm64-v8a/`).
- **Zero-PRoot, Zero-Termux Native Execution Runtime** (`com.example.engine.*`):
  - `LocalNetworkProxy`: Loopback `127.0.0.1` HTTP `CONNECT` DNS proxy routing musl binary network calls through Android's native `netd` stack without `/etc/resolv.conf` or root.
  - `RuntimeEnvironment`: SELinux W^X-compliant symlinked musl library loader (`<home>/lib -> nativeLibraryDir`), CA cert extraction (`cacert.pem` + `AndroidCAStore` fallback), workspace git auto-initialization, and `opencode.json` management.
  - `OpenCodeEngineManager` & `OpenCodeForegroundService`: Background `opencode serve --hostname 127.0.0.1 --port 4096` daemon with `/global/health` monitoring, WakeLock, live log streaming, and notification controls.
- **4-Tab OpencodeX Mobile Studio UI** (Jetpack Compose, Material 3, Obsidian Terminal dark theme, bundled `Space Grotesk` + `Inter` + `JetBrains Mono` fonts, custom adaptive launcher icon):
  - **Workbench**: Full-screen embedded OpenCode WebView (plus Engine Launchpad & remote server connection).
  - **Shell**: Real on-device interactive shell using bundled `busybox`, `rg`, `git`, and `opencode` wrappers.
  - **Files**: On-device workspace browser, project root switcher, and inline monospace code editor.
  - **Engine**: Live daemon controls, bundled native ARM64 binary inspector, AI provider API keys & `opencode.json` editor, and real-time console logs.

## [1.0.0] - 2026-12-08

### Added
- Initialized **OpencodeX** Android project structure (Kotlin, Jetpack Compose, Material 3, Gradle 9.3.1, Compile SDK 36.1).
- Configured unique Android application ID (`com.aistudio.opencodex.tm84kq`) and centralized semantic version management via `version.properties`.
- Added GitHub Actions CI workflow (`.github/workflows/android-ci.yml`) for unit tests, deterministic Debug APK builds, and persistent-keystore Release APK builds.
- Added GitHub Actions Release workflow (`.github/workflows/release.yml`) for automated tagged GitHub Releases with Debug APK, Release APK, and SHA-256 checksums.
- Added full repository documentation: `README.md`, `LICENSE` (MIT), `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, `docs/KEYSTORE_SETUP.md`, and `docs/VERSIONING.md`.
- Added GitHub Issue and Pull Request templates under `.github/`.
- Hardened `.gitignore` and `.gitattributes` to prevent accidental commits of keystores, `.env` secrets, or local build artifacts.
- Initialized isolated `opencodex-memory` orphan branch for continuity tracking, specs, and feature preservation.
