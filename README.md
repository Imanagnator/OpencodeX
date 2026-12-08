# OpencodeX

[![Android CI](https://github.com/Imanagnator/OpencodeX/actions/workflows/android-ci.yml/badge.svg)](https://github.com/Imanagnator/OpencodeX/actions/workflows/android-ci.yml)
[![Release Build](https://github.com/Imanagnator/OpencodeX/actions/workflows/release.yml/badge.svg)](https://github.com/Imanagnator/OpencodeX/actions/workflows/release.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**OpencodeX** is a modern Android application built with Kotlin, Jetpack Compose, and Material Design 3, maintained by **Tamal Mitra**.

---

## Key Highlights

- **Modern Android Stack**: Kotlin, Jetpack Compose, Material 3, Gradle Kotlin DSL, and Version Catalogs (`gradle/libs.versions.toml`).
- **Automated CI/CD**: GitHub Actions automatically runs unit tests and produces both **Debug** and **Release** APKs.
- **Deterministic Signing (No Random Keys)**:
  - **Debug APKs** always sign with the consistent project debug keystore (`debug.keystore.base64`).
  - **Release APKs** always sign with your single persistent upload keystore (`upload` alias) stored securely in GitHub Actions Secrets — never generated randomly.
- **Single-Source Versioning**: App version numbers (`versionName` & `versionCode`) are managed centrally in [`version.properties`](version.properties).

---

## Project Structure

```text
OpencodeX/
├── .github/
│   ├── ISSUE_TEMPLATE/         # Bug report & feature request templates
│   ├── PULL_REQUEST_TEMPLATE.md
│   └── workflows/
│       ├── android-ci.yml      # Tests + Debug & Release APK builds on push/PR
│       └── release.yml         # Automated GitHub Release publishing on v* tags
├── app/
│   ├── src/main/               # Android application source & resources
│   └── build.gradle.kts        # App module Gradle config (reads version.properties)
├── docs/
│   ├── KEYSTORE_SETUP.md       # First-time persistent release keystore setup guide
│   └── VERSIONING.md           # Semantic versioning & release workflow guide
├── gradle/
│   ├── libs.versions.toml      # Centralized dependency version catalog
│   └── wrapper/                # Gradle Wrapper (Gradle 9.3.1)
├── version.properties          # Single source of truth for versionName & versionCode
├── CHANGELOG.md                # Release history
├── CONTRIBUTING.md             # Contribution & Git workflow guidelines
├── CODE_OF_CONDUCT.md          # Community standards
├── SECURITY.md                 # Security & secret handling policy
└── LICENSE                     # MIT License (Tamal Mitra)
```

---

## Getting Started

### Prerequisites

- **JDK 21** (Temurin recommended)
- **Android SDK** (Compile SDK 36.1, Min SDK 24, Target SDK 36)
- **Git**

### Building Locally

1. **Clone the repository**
   ```bash
   git clone https://github.com/Imanagnator/OpencodeX.git
   cd OpencodeX
   ```

2. **Prepare the consistent Debug keystore**
   ```bash
   base64 --decode debug.keystore.base64 > debug.keystore
   ```

3. **Build the Debug APK**
   ```bash
   ./gradlew assembleDebug
   ```
   Output: `app/build/outputs/apk/debug/app-debug.apk`

4. **Build the Signed Release APK**
   Follow the one-time setup in [`docs/KEYSTORE_SETUP.md`](docs/KEYSTORE_SETUP.md), then run:
   ```bash
   KEYSTORE_PATH="$(pwd)/my-upload-key.jks" \
   STORE_PASSWORD="your-store-password" \
   KEY_PASSWORD="your-key-password" \
   ./gradlew assembleRelease
   ```
   Output: `app/build/outputs/apk/release/app-release.apk`

5. **Run Unit Tests**
   ```bash
   ./gradlew testDebugUnitTest
   ```

---

## Automated APK Downloads (GitHub Actions)

Every push to `main` runs the **Android CI** workflow:
1. Open the **Actions** tab on GitHub.
2. Click the latest workflow run.
3. Under **Artifacts**, download:
   - `OpencodeX-v<version>-debug-apk` (always available immediately)
   - `OpencodeX-v<version>-release-apk` (available once the 3 keystore secrets are added)

To publish a formal GitHub Release with attached Debug & Release APKs and SHA-256 checksums, push a version tag (e.g., `v1.0.0`) or run the **Release Build** workflow manually from the **Actions** tab. See [`docs/VERSIONING.md`](docs/VERSIONING.md).

---

## Documentation

- [First-Time Keystore Setup Guide](docs/KEYSTORE_SETUP.md)
- [Versioning & Release Guide](docs/VERSIONING.md)
- [Changelog](CHANGELOG.md)
- [Contributing Guidelines](CONTRIBUTING.md)
- [Security Policy](SECURITY.md)
- [Code of Conduct](CODE_OF_CONDUCT.md)

---

## Author & License

Created and maintained by **Tamal Mitra**.
Licensed under the [MIT License](LICENSE).
