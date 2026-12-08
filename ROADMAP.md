# OpencodeX Roadmap

## Completed Milestones
- **v1.0.0**: Project bootstrap, CI/CD pipelines, deterministic signing setup, `opencodex-memory` continuity branch.
- **v1.1.0**: Bundled native ARM64 OpenCode v2.4.6 runtime (`scripts/fetch_opencode_runtime.sh`), zero-PRoot SELinux W^X loader, loopback DNS proxy, foreground service.
- **v2.0.0**: Removed WebView and generic 4-tab studio dashboard; built Pure Native OpenCode v2.4.6 REST + SSE client preserving login-free Free models, private workspace management, and the archival Ship's Logbook Compose UI.
- **v2.1.0**: Redesigned UI into sleek midnight dark & crisp light OpenCode AI chat interface (`Plus Jakarta Sans` + `JetBrains Mono`, glowing `>_` badge, interactive model/mode pill, slide-in Conversations & Workspace drawer with search & Markdown export, 2x2 starter cards, syntax-highlighted code blocks, `OpenDocument` file attach, 3-way theme toggle); added real First-Install Setup & Download flow (`RuntimeSetupManager` downloading Mozilla CA certs & `models.dev` catalog with live progress, workspace provisioning, local server boot, and persisted setup completion).

## Next Planned Milestones
- **v2.2.0**:
  - Session revert/fork controls (`POST /api/session/:id/revert/stage` & commit) directly inside chat messages.
  - Interactive workspace file viewer/tree inside the side drawer.
  - Persistent signed Release APK publication once Tamal uploads the 3 keystore secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
