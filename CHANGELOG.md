# Changelog

All notable changes to **OpencodeX** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Planned
- Core OpencodeX application features and UI screens (to be defined per project roadmap).

## [1.0.0] - 2026-12-08

### Added
- Initialized **OpencodeX** Android project structure (Kotlin, Jetpack Compose, Material 3, Gradle 9.3.1, Compile SDK 36.1).
- Configured unique Android application ID (`com.aistudio.opencodex.tm84kq`) and centralized semantic version management via `version.properties`.
- Added GitHub Actions CI workflow (`.github/workflows/android-ci.yml`) for unit tests, deterministic Debug APK builds, and persistent-keystore Release APK builds.
- Added GitHub Actions Release workflow (`.github/workflows/release.yml`) for automated tagged GitHub Releases with Debug APK, Release APK, and SHA-256 checksums.
- Added full repository documentation: `README.md`, `LICENSE` (MIT), `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, `docs/KEYSTORE_SETUP.md`, and `docs/VERSIONING.md`.
- Added GitHub Issue and Pull Request templates under `.github/`.
- Hardened `.gitignore` and `.gitattributes` to prevent accidental commits of keystores, `.env` secrets, or local build artifacts.
- Initialized isolated `opencodex-memory` orphan branch for continuity tracking, specs, and feature preservation.
