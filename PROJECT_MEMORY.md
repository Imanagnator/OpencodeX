# OpencodeX — Master Project Memory & Continuity Ledger

> **Purpose:** Single source of truth for every minor and major specification, feature, architectural invariant, and workflow rule in **OpencodeX**. Read before every major change and update after every completed task so no feature is ever downgraded or forgotten.

## 1. Ownership & Repository Metadata
- **Owner / Author:** Tamal Mitra
- **GitHub Repository:** `https://github.com/Imanagnator/OpencodeX`
- **Main Branch:** `main`
- **Project Memory Branch:** `opencodex-memory` (isolated orphan branch; never merged into `main`)
- **Push Cooldown Rule:** Always wait **20–30 seconds** between consecutive `git push` commands.
- **Post-Task Sync Rule:** Push verified progress to `main` (and update `opencodex-memory` whenever specs/features/architecture change) after completing each task.
- **Visibility Note:** `Imanagnator/OpencodeX` is currently Public. Switching repo visibility to Private in GitHub Settings is required for true access restriction. Never store tokens, passwords, or keystores in this branch.

## 2. Android Application Identity & Constraints
- **App Name:** `OpencodeX` (`metadata.json`, `app/src/main/res/values/strings.xml`, `settings.gradle.kts`)
- **Application ID:** `com.aistudio.opencodex.tm84kq` (NEVER change once set)
- **Namespace:** `com.example` (NEVER rename package directory structure)
- **SDK Configuration:** `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1`
- **Current Version:** `1.1.0` (`VERSION_CODE=2`, managed in `version.properties`)
- **Toolchain:** Kotlin `2.4.21`, AGP `9.1.1`, Gradle `9.3.1`, JDK `21` (Temurin), Jetpack Compose + Material 3
- **Critical Packaging Rules (`app/build.gradle.kts`):**
  - `packaging.jniLibs.useLegacyPackaging = true` + `android:extractNativeLibs="true"` (mandatory so Android extracts ARM64 binaries to executable `nativeLibraryDir` under SELinux W^X)
  - `packaging.jniLibs.keepDebugSymbols += setOf("**/*.so")` (CRITICAL: never strip `libopencode_bin.so`, as stripping destroys Bun's appended JS payload!)

## 3. Standalone Bundled ARM64 OpenCode Engine (`scripts/fetch_opencode_runtime.sh`)
Fetched, SHA-256 verified, cached, and bundled automatically during GitHub Actions builds (git-ignored from repo history):
- `libopencode_bin.so`: Official `anomalyco/opencode` `v2.4.6` (`opencode-linux-arm64-musl.tar.gz`)
- `libld_musl.so`: Alpine `v3.21` `aarch64` `ld-musl-aarch64.so.1`
- `libstdcxx.so` & `libgcc_s.so`: Alpine `v3.21` `aarch64` C++ & GCC runtime
- `librg.so`: Official `BurntSushi/ripgrep` `16.0.0` (`aarch64-unknown-linux-musl`)
- `libbusybox.so`: Alpine `v3.21` `aarch64` `busybox-static` (POSIX sh + 50+ Unix applets)
- `libgit_bin.so` + 14 Alpine musl shared libs (`liboc_*.so`): Native ARM64 `git` CLI with full TLS/curl/pcre2/zlib closure
- `assets/runtime/cacert.pem`: Alpine `ca-certificates-bundle` PEM root store (with `AndroidCAStore` fallback)
- `assets/runtime/soname-map.json` & `runtime-manifest.json`: Symlink mapping & verified SHA-256 manifest

## 4. On-Device Execution Architecture (Zero PC, Zero Termux, Zero PRoot, Zero Root)
- **`LocalNetworkProxy.kt`**: Loopback-only `127.0.0.1` HTTP `CONNECT` & HTTP proxy resolving DNS via Android `netd` so musl binaries reach external APIs without `/etc/resolv.conf`.
- **`RuntimeEnvironment.kt`**: Creates SELinux W^X-compliant symlinks `<home>/lib/<soname> -> <nativeLibDir>/<file>` (keeping executable inode inside `nativeLibraryDir`), BusyBox/rg symlinks in `.native-bin`, CA cert extraction, `.gitconfig`, `opencode.json`, and workspace `.git` initialization.
- **`OpenCodeEngineManager.kt`**: Spawns `libld_musl.so --library-path <home>/lib:<nd> libopencode_bin.so serve --hostname 127.0.0.1 --port 4096 --print-logs --log-level INFO`, polls `/global/health`, streams 500-line log ring buffer, and executes interactive shell commands with `git`/`opencode` musl wrappers.
- **`OpenCodeForegroundService.kt`**: `dataSync` Foreground Service with WakeLock and persistent notification + Stop action.

## 5. Mobile Studio UI (4-Tab Adaptive Compose App)
- **Theme & Branding:** Obsidian Terminal dark-first M3 theme (`#0B0E14`, Emerald `#10B981`, Cyan `#38BDF8`), bundled `Space Grotesk` + `Inter` + `JetBrains Mono` fonts, custom adaptive chevron-X launcher icon.
- **Tab 1 — Workbench (`WorkbenchScreen.kt`)**: Full-screen embedded OpenCode WebView connected to `http://127.0.0.1:4096` (or optional remote URL) + Engine Launchpad.
- **Tab 2 — Shell (`ShellScreen.kt`)**: Real on-device interactive shell with quick command chips, exit codes, and execution timing.
- **Tab 3 — Files (`WorkspaceScreen.kt`)**: Real on-device workspace file manager, folder/file creator, active project switcher, and inline monospace code editor.
- **Tab 4 — Engine (`EngineScreen.kt`)**: Start/Restart/Stop controls, native ARM64 binary inspector, private AI provider key storage (Anthropic, OpenAI, Gemini, OpenRouter), validated `opencode.json` editor, and live log console.

## 6. Signing & Non-Downgrade Invariants
- **NO RANDOM KEYS EVER.** Debug uses `debug.keystore.base64`; Release strictly uses Tamal Mitra's persistent `upload` keystore via GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
- Never delete, simplify, or downgrade any active feature in `FEATURE_LEDGER.json`.
