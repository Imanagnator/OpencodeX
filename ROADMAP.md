# OpencodeX Roadmap

## Completed Milestones
- **v1.0.0**: Project bootstrap, CI/CD pipelines, deterministic signing setup, `opencodex-memory` continuity branch.
- **v1.1.0**: Bundled native ARM64 OpenCode v2.4.6 runtime (`scripts/fetch_opencode_runtime.sh`), zero-PRoot SELinux W^X loader, loopback DNS proxy, foreground service.
- **v2.0.0**: Removed WebView and generic 4-tab studio dashboard; built Pure Native OpenCode v2.4.6 REST + SSE client preserving login-free Free models, private workspace management, and archival Compose UI.
- **v2.1.0**: Redesigned UI into sleek midnight dark & crisp light OpenCode AI chat interface (`Plus Jakarta Sans` + `JetBrains Mono`, glowing `>_` badge, interactive model/mode pill, slide-in Conversations & Workspace drawer with search & Markdown export, 2x2 starter cards, syntax-highlighted code blocks, `OpenDocument` file attach, 3-way theme toggle) with first-install setup flow.
- **v3.0.0**: Pivoted to AntiGem-style Path B architecture with exact 10-character `applicationId = "dev.ocodex"` and `targetSdk = 28`; built zero-dependency pure-Go ARM64 bridge (`libbridge.so`, `:1244`, Bearer token auth, Android DNS/TLS fixes, zero-buffering SSE proxy, `relocate-debs`, `patch-prefix`); implemented real first-launch Termux `bootstrap-aarch64.zip` 10-byte patcher, APT/dpkg relocation hooks, and SHA-256 verified native Android Bionic OpenCode `v2.4.6` (`bd-loser/opencode-bionic`) installer.

## Next Planned Milestones
- **v3.1.0**:
  - Real ARM64 device verification & tuning of `pkg install git/ripgrep/node` auto-relocation hooks and `opencode serve` startup logs.
  - Session revert/fork controls (`POST /api/session/:id/revert/stage` & commit) directly inside chat messages.
  - Interactive workspace file viewer/tree powered by `/api/bridge/files` and `/api/bridge/git/status` inside the side drawer.
  - Persistent signed Release APK publication once Tamal uploads the 3 keystore secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
