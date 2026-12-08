# OpencodeX — Living Roadmap & Continuity Log

## Phase 0: Workspace & Release Foundation (Completed — v1.0.0)
- [x] Verify live GitHub workspace access (`Imanagnator/OpencodeX`)
- [x] Configure Android app identity (`OpencodeX`, `com.aistudio.opencodex.tm84kq`)
- [x] Implement single-source versioning (`version.properties`)
- [x] Author full professional repo docs, MIT license (Tamal Mitra), issue/PR templates, and first-time keystore guide
- [x] Configure GitHub Actions CI (`android-ci.yml`) and Release (`release.yml`) workflows for Debug + Release APKs with deterministic signing
- [x] Establish isolated project memory store on `opencodex-memory` orphan branch

## Phase 1: One-Time Owner Keystore Setup (Pending User Action)
- [ ] Generate persistent `my-upload-key.jks` (`-alias upload`) locally and back it up safely
- [ ] Add `RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` to GitHub Actions Secrets
- [ ] Run **Android CI** or push tag `v1.0.0` to verify first signed Release APK artifact

## Phase 2: OpencodeX Core Application Features (Awaiting Product Specification)
- [ ] Custom adaptive launcher icon & Material 3 brand theme
- [ ] Core OpencodeX user screens, architecture, data persistence, and feature specs (to be recorded here and in `FEATURE_LEDGER.json` before implementation)
