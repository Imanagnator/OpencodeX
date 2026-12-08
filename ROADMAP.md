# OpencodeX Roadmap

## Completed Milestones
- **v1.0.0**: Project bootstrap, CI/CD pipelines, deterministic signing setup, `opencodex-memory` continuity branch.
- **v1.1.0**: Bundled native ARM64 OpenCode v2.4.6 runtime (`scripts/fetch_opencode_runtime.sh`), zero-PRoot SELinux W^X loader, loopback DNS proxy, foreground service.
- **v2.0.0**: Removed WebView and generic 4-tab studio dashboard; built Pure Native OpenCode v2.4.6 REST + SSE client preserving login-free Free models, private workspace management, and the archival Ship's Logbook Compose UI; tagged `v2.0.0`.

## Next Planned Milestones
- **v2.1.0**:
  - Image/file attachment picker in composer using zero-permission Android Photo Picker (`PickVisualMedia`) wired to `POST /api/session/:id/prompt` `files` payload.
  - Session revert/fork controls (`POST /api/session/:id/revert/stage` & commit) inside the logbook entries.
  - Persistent signed Release APK publication once Tamal uploads the 3 keystore secrets (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
