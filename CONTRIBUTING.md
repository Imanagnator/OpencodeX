# Contributing to OpencodeX

Thank you for your interest in contributing to **OpencodeX**! Follow these guidelines to keep the repository clean, predictable, and easy to maintain.

## Branching Model

- `main`: Always buildable and deployable. All changes reach `main` via verified commits or pull requests.
- `feat/<short-name>`: New features (e.g., `feat/code-editor-tabs`).
- `fix/<short-name>`: Bug fixes (e.g., `fix/apk-signing-path`).
- `docs/<short-name>`: Documentation-only updates.
- `chore/<short-name>`: Maintenance, dependency updates, or CI workflow updates.
- `opencodex-memory`: Dedicated orphan branch storing project memory, specs, and feature ledgers. Never merge this branch into `main`.

## Commit Message Convention

We follow [Conventional Commits](https://www.conventionalcommits.org/):

```text
<type>(<optional-scope>): <short imperative summary>
```

Common types:
- `feat`: A new user-facing feature
- `fix`: A bug fix
- `docs`: Documentation changes
- `ci`: GitHub Actions or build pipeline changes
- `refactor`: Code restructuring without behavior changes
- `test`: Adding or updating tests
- `chore`: Version bumps, tooling, or housekeeping

Examples:
- `feat(editor): add syntax highlighting support`
- `fix(ci): decode debug keystore before assembleDebug`
- `chore(release): bump version to 1.1.0`

## Pull Request Checklist

Before opening a pull request:
1. Run `./gradlew testDebugUnitTest` and confirm all tests pass.
2. Run `./gradlew assembleDebug` and verify the build compiles cleanly.
3. Never commit secrets, `.env` files, personal access tokens, or `.jks`/`.keystore` files.
4. Update `CHANGELOG.md` under `[Unreleased]` for any user-facing change.
5. Keep existing features intact — never downgrade or delete working functionality without explicit approval.

## Code of Conduct

All contributors must adhere to our [Code of Conduct](CODE_OF_CONDUCT.md).
