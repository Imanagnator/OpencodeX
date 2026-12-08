# OpencodeX — Master Project Memory & Continuity Ledger

> **Purpose:** Single source of truth for every minor and major specification, feature, architectural invariant, and workflow rule in **OpencodeX**. Read before every major change and update after every completed task so no feature is ever downgraded or forgotten.

## 1. Ownership & Repository Metadata
- **Owner / Author:** Tamal Mitra
- **GitHub Repository:** `https://github.com/Imanagnator/OpencodeX`
- **Main Branch:** `main`
- **Project Memory Branch:** `opencodex-memory` (isolated orphan branch; never merged into `main`)
- **Push Cooldown Rule:** Always wait **20–30 seconds** between consecutive `git push` commands.
- **Post-Task Sync Rule:** Push verified progress to `main` (and update `opencodex-memory` whenever specs/features/architecture change) after completing each task.
- **Visibility Note:** As of 2026-12-08, `Imanagnator/OpencodeX` is a **Public** repository. While `opencodex-memory` is hidden from the `main` branch tree, making the repository **Private** in GitHub Settings is required if true access restriction is desired. Never store tokens, passwords, or keystores in this branch.

## 2. Android Application Identity & Constraints
- **App Name:** `OpencodeX` (`metadata.json`, `app/src/main/res/values/strings.xml`, `settings.gradle.kts`)
- **Application ID:** `com.aistudio.opencodex.tm84kq` (NEVER change once set)
- **Namespace:** `com.example` (NEVER rename package directory structure)
- **SDK Configuration:** `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1`
- **Toolchain:** Kotlin `2.4.21`, AGP `9.1.1`, Gradle `9.3.1`, JDK `21` (Temurin), Jetpack Compose + Material 3
- **Versioning Source of Truth:** `version.properties` (`VERSION_MAJOR=1`, `VERSION_MINOR=0`, `VERSION_PATCH=0`, `VERSION_CODE=1`)

## 3. Signing & APK Delivery Invariants (NON-NEGOTIABLE)
- **NO RANDOM KEYS EVER:** Neither CI nor local scripts may generate ad-hoc/random signing keys.
- **Debug APK Signing:** Always uses deterministic `debug.keystore.base64` decoded to `debug.keystore` (matching AI Studio). Never modify `debug.keystore.base64` or `signingConfigs` in `app/build.gradle.kts`.
- **Release APK Signing:** Always uses Tamal Mitra's single persistent keystore (`my-upload-key.jks`, alias `upload`) via GitHub Actions Secrets:
  - `RELEASE_KEYSTORE_BASE64`
  - `STORE_PASSWORD`
  - `KEY_PASSWORD`
- **APK Outputs:** Both Debug APK and Release APK are produced with SHA-256 checksums via `.github/workflows/android-ci.yml` and `.github/workflows/release.yml`.

## 4. Non-Downgrade Guarantee
Every implemented feature listed in `FEATURE_LEDGER.json` is protected:
1. Never delete, simplify, or downgrade existing working features or APIs.
2. Never add dead-end UI buttons, hardcoded mocks, or placeholders.
3. Verify `./gradlew :app:testDebugUnitTest` and build compilation before every push to `main`.
4. Update `CHANGELOG.md`, `PROJECT_MEMORY.md`, `FEATURE_LEDGER.json`, and `ROADMAP.md` whenever capabilities evolve.
