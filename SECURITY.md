# Security Policy

## Supported Versions

| Version | Supported |
| ------- | --------- |
| 1.x     | Yes       |

## Reporting a Vulnerability

If you discover a security vulnerability in **OpencodeX**, please **do not** open a public GitHub Issue containing exploit details or exposed credentials.

Instead:
1. Enable or use **GitHub Private Vulnerability Reporting** under the repository's **Security** tab (`Security -> Advisories -> Report a vulnerability`), or
2. Contact the project owner (**Tamal Mitra**) privately.

Please include:
- A clear description of the vulnerability and its impact
- Steps to reproduce the issue
- Any suggested fix or mitigation

## Secret & Signing Key Handling Rules

To protect the project and its users:
- **Never commit** Personal Access Tokens (PATs), API keys, `.env` files, or release keystore files (`*.jks`, `*.keystore`, `*.p12`) to Git.
- Store all release signing credentials exclusively in **GitHub Actions Repository Secrets** (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
- Rotate any token immediately if it is ever accidentally shared or exposed.

## On-Device Secret Boundaries (v4.5.4 audit)

OpencodeX runs a full Linux userland inside one Android app UID. These are the
verified trust boundaries as of 4.5.4 — reproduced from the actual code paths,
not assumptions:

- **API keys at rest**: all provider keys, the remote-server password and BYOAK
  harness keys are encrypted with an AES-256-GCM key held in the Android
  Keystore (`KeyVault`). On a device with a broken keystore they degrade to an
  explicitly `plain:v1:`-marked value (logged); on a lost keystore key the
  ciphertext becomes undecryptable and the user re-enters the key.
- **Bridge auth token** (`BRIDGE_AUTH_TOKEN`): stripped from the OpenCode child
  environment since 4.5.3.
- **OpenCode Basic-auth password** (`OPENCODE_PASSWORD`): MUST remain in the
  OpenCode child environment — it is the bundled binary's only documented
  credential mechanism. Bridge-spawned shells never see it (`shellEnv` is a
  fixed env set). Shell/PTY processes spawned by OpenCode itself inherit its
  environment (upstream behavior); treat any process inside the app UID as
  within the same trust domain.
- **`?token=` query-param auth removed (4.5.4)**: Bearer header only, so
  secrets never appear in URLs.
- **Bootstrap integrity**: the Termux bootstrap archive is pinned to a known
  release tag + SHA-256 and verified fail-closed before extraction; a mirror
  override can change the source, never the accepted bytes.
