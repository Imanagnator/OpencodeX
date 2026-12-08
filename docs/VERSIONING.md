# Versioning & Release Guide (OpencodeX)

**OpencodeX** uses [Semantic Versioning 2.0.0](https://semver.org/) and a single source of truth in `version.properties`.

## How `version.properties` Works

```properties
VERSION_MAJOR=1
VERSION_MINOR=0
VERSION_PATCH=0
VERSION_CODE=1
```

- **`VERSION_MAJOR`**: Breaking or major milestone releases (`1.0.0` → `2.0.0`).
- **`VERSION_MINOR`**: New features added in a backward-compatible way (`1.0.0` → `1.1.0`).
- **`VERSION_PATCH`**: Bug fixes and small improvements (`1.0.0` → `1.0.1`).
- **`VERSION_CODE`**: Integer that **must strictly increase by +1** on every release (`1`, `2`, `3`, ...). Android requires a higher `versionCode` to install updates over an older APK.

Both `app/build.gradle.kts` and `.github/workflows/*.yml` read `version.properties` automatically.

---

## How to Publish a New Release

1. Update `version.properties` (bump `VERSION_MAJOR`/`MINOR`/`PATCH` and increment `VERSION_CODE` by `1`).
2. Move your notes in `CHANGELOG.md` from `[Unreleased]` into a new dated version heading (e.g., `## [1.1.0] - YYYY-MM-DD`).
3. Commit and push to `main`:
   ```bash
   git add version.properties CHANGELOG.md
   git commit -m "chore(release): bump version to 1.1.0"
   git push origin main
   ```
4. Wait 20–30 seconds (project push cooldown policy), then push the matching Git tag:
   ```bash
   git tag -a v1.1.0 -m "Release v1.1.0"
   git push origin v1.1.0
   ```
5. GitHub Actions (`release.yml`) will automatically:
   - Run all unit tests
   - Build the signed **Debug APK** (`OpencodeX-v1.1.0-debug.apk`)
   - Build the signed **Release APK** (`OpencodeX-v1.1.0-release.apk`) using your persistent `upload` keystore
   - Generate `checksums-sha256.txt`
   - Publish a GitHub Release under the **Releases** tab with all files attached

---

## Git Push Cooldown Policy

To avoid triggering rapid overlapping GitHub Actions runs and rate limits, always leave a **20–30 second cooldown** between consecutive `git push` operations.
