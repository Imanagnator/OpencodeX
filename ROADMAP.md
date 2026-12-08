# OpencodeX — Living Roadmap & Continuity Log

## Phase 0: Workspace & Release Foundation (Completed — v1.0.0)
- [x] Verify live GitHub workspace access (`Imanagnator/OpencodeX`)
- [x] Configure Android app identity (`OpencodeX`, `com.aistudio.opencodex.tm84kq`)
- [x] Implement single-source versioning (`version.properties`)
- [x] Author full professional repo docs, MIT license (Tamal Mitra), issue/PR templates, and first-time keystore guide
- [x] Configure GitHub Actions CI (`android-ci.yml`) and Release (`release.yml`) workflows
- [x] Establish isolated project memory store on `opencodex-memory` orphan branch

## Phase 1: Standalone Bundled ARM64 OpenCode Engine & Mobile IDE (Completed — v1.1.0)
- [x] Create `scripts/fetch_opencode_runtime.sh` to SHA-256 verify and bundle real ARM64 `opencode v2.4.6`, `ld-musl`, `libstdc++`, `libgcc_s`, `ripgrep 16.0.0`, `busybox-static`, `git` + musl libs, and CA certs in GitHub Actions
- [x] Implement loopback HTTP `CONNECT` DNS proxy (`LocalNetworkProxy.kt`) for zero-PRoot, zero-root DNS resolution
- [x] Implement SELinux W^X-safe `RuntimeEnvironment.kt` (`home/lib` symlinks to `nativeLibraryDir`, CA cert export, git init, `opencode.json`)
- [x] Implement `OpenCodeEngineManager.kt` & `OpenCodeForegroundService.kt` (`dataSync`, WakeLock, `/global/health` polling, live log streaming)
- [x] Build 4-tab Obsidian Terminal Jetpack Compose IDE (`Workbench`, `Shell`, `Files`, `Engine`) with custom adaptive launcher icon & bundled Google Fonts
- [x] Add Robolectric unit tests verifying `LocalNetworkProxy`, `RuntimeConfigStore`, and `RuntimeEnvironment`

## Phase 2: One-Time Owner Keystore Setup (Pending User Action)
- [ ] Generate persistent `my-upload-key.jks` (`-alias upload`) locally and back it up safely
- [ ] Add `RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` to GitHub Actions Secrets
- [ ] Run **Android CI** or push tag `v1.1.0` to verify signed Release APK publication

## Phase 3: Future Power-User Capabilities (Planned)
- [ ] True interactive PTY terminal (real VT100/ANSI emulator for interactive CLIs like `vim` / `htop`)
- [ ] SAF / external storage folder picker for editing projects outside app-private storage
- [ ] Optional MCP server manager & one-click runtime version updater
- [ ] Optional Wireless ADB / Shizuku device automation bridge
