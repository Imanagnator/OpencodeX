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
