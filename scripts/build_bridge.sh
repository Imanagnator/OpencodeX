#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles opencodex_bridge into app/src/main/jniLibs/arm64-v8a/libbridge.so
# (static pure-Go Android ARM64 binary, ~7-9 MB, zero external dependencies).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BRIDGE_DIR="$ROOT_DIR/opencodex_bridge"
JNILIBS_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
ASSETS_DIR="$ROOT_DIR/app/src/main/assets/runtime"
OUT_BIN="$JNILIBS_DIR/libbridge.so"

# P3-1: single source of truth for the bridge version — read the app version
# from version.properties and inject it into the Go binary via -ldflags. The
# bridge's `version` output and /api/bridge/health therefore always match the
# APK version (the old dual constants drifted: bridge said 4.1.1 while the
# app was on 4.2.x).
source "$ROOT_DIR/version.properties"
APP_VERSION="${VERSION_MAJOR}.${VERSION_MINOR}.${VERSION_PATCH}"

echo "==> OpencodeX bridge version: $APP_VERSION"

mkdir -p "$JNILIBS_DIR" "$ASSETS_DIR"

echo "==> Running Go bridge unit tests..."
(cd "$BRIDGE_DIR" && go test -v ./...)

echo "==> Cross-compiling Android ARM64 libbridge.so..."
(
  cd "$BRIDGE_DIR"
  GOOS=android GOARCH=arm64 CGO_ENABLED=0 \
    go build -trimpath -ldflags="-s -w -X main.bridgeVersion=$APP_VERSION" -o "$OUT_BIN" .
)

chmod 755 "$OUT_BIN"
SHA="$(sha256sum "$OUT_BIN" | awk '{print $1}')"
SIZE="$(stat -c%s "$OUT_BIN" 2>/dev/null || stat -f%z "$OUT_BIN")"
BUILT_UTC="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

cat > "$ASSETS_DIR/bridge-manifest.json" <<EOF
{
  "bundled": true,
  "bridgeVersion": "${APP_VERSION}",
  "targetPackage": "dev.ocodex",
  "abi": "arm64-v8a",
  "binary": "libbridge.so",
  "sizeBytes": ${SIZE},
  "sha256": "${SHA}",
  "builtAtUtc": "${BUILT_UTC}"
}
EOF

echo "==> Built $OUT_BIN ($SIZE bytes, sha256=$SHA)"
