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
