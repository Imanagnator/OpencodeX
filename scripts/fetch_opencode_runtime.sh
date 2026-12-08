#!/usr/bin/env bash
# Fetches and verifies real upstream ARM64 (aarch64) musl binaries for OpencodeX
# and stages them into app/src/main/jniLibs/arm64-v8a/ and app/src/main/assets/runtime/.
#
# Binaries bundled (no PRoot, no Termux, no PC required on device):
#   - OpenCode engine (anomalyco/opencode linux-arm64-musl) -> libopencode_bin.so
#   - musl dynamic loader (Alpine aarch64 ld-musl-aarch64.so.1) -> libld_musl.so
#   - libstdc++ & libgcc_s (Alpine aarch64) -> libstdcxx.so, libgcc_s.so
#   - ripgrep (BurntSushi/ripgrep aarch64-unknown-linux-musl) -> librg.so
#   - busybox-static (Alpine aarch64) -> libbusybox.so
#   - git + musl shared library closure (Alpine aarch64) -> libgit_bin.so + liboc_*.so
#   - CA certificates bundle (Alpine aarch64) -> assets/runtime/cacert.pem

set -euo pipefail

OPENCODE_VERSION="${OPENCODE_VERSION:-2.4.6}"
RIPGREP_VERSION="${RIPGREP_VERSION:-16.0.0}"
ALPINE_BRANCH="${ALPINE_BRANCH:-v3.21}"
ALPINE_MIRROR="${ALPINE_MIRROR:-https://dl-cdn.alpinelinux.org/alpine/${ALPINE_BRANCH}/main/aarch64}"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI_DIR="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a"
ASSETS_DIR="${ROOT_DIR}/app/src/main/assets/runtime"
CACHE_DIR="${OPENCODEX_RUNTIME_CACHE:-${ROOT_DIR}/.runtime-cache}"
WORK_DIR="$(mktemp -d)"

cleanup() {
  rm -rf "${WORK_DIR}"
}
trap cleanup EXIT

mkdir -p "${JNI_DIR}" "${ASSETS_DIR}" "${CACHE_DIR}"

echo "=== OpencodeX ARM64 Native Engine Bundler ==="
echo "OpenCode: v${OPENCODE_VERSION} | Ripgrep: ${RIPGREP_VERSION} | Alpine: ${ALPINE_BRANCH}"

# 1. Fetch & verify OpenCode linux-arm64-musl binary
OC_TAR="${CACHE_DIR}/opencode-v${OPENCODE_VERSION}-linux-arm64-musl.tar.gz"
OC_SUMS="${CACHE_DIR}/opencode-v${OPENCODE_VERSION}-SHA256SUMS"
if [ ! -f "${OC_TAR}" ]; then
  echo "[1/5] Downloading anomalyco/opencode v${OPENCODE_VERSION} (linux-arm64-musl)..."
  curl -fsSL --retry 3 -o "${OC_SUMS}" \
    "https://github.com/anomalyco/opencode/releases/download/v${OPENCODE_VERSION}/SHA256SUMS"
  curl -fsSL --retry 3 -o "${OC_TAR}" \
    "https://github.com/anomalyco/opencode/releases/download/v${OPENCODE_VERSION}/opencode-linux-arm64-musl.tar.gz"
  EXPECTED_SHA="$(awk '/opencode-linux-arm64-musl\.tar\.gz$/ {print $1}' "${OC_SUMS}")"
  ACTUAL_SHA="$(sha256sum "${OC_TAR}" | awk '{print $1}')"
  if [ -z "${EXPECTED_SHA}" ] || [ "${EXPECTED_SHA}" != "${ACTUAL_SHA}" ]; then
    echo "ERROR: OpenCode SHA-256 verification failed! expected=${EXPECTED_SHA} actual=${ACTUAL_SHA}"
    rm -f "${OC_TAR}"
    exit 1
  fi
  echo "  Verified OpenCode SHA-256: ${ACTUAL_SHA}"
else
  echo "[1/5] Using cached OpenCode v${OPENCODE_VERSION} archive."
fi

mkdir -p "${WORK_DIR}/opencode"
tar -xzf "${OC_TAR}" -C "${WORK_DIR}/opencode"
cp "${WORK_DIR}/opencode/opencode" "${JNI_DIR}/libopencode_bin.so"
chmod 755 "${JNI_DIR}/libopencode_bin.so"

# 2. Fetch & verify Ripgrep aarch64-unknown-linux-musl binary
RG_TAR="${CACHE_DIR}/ripgrep-${RIPGREP_VERSION}-aarch64-musl.tar.gz"
RG_SHA="${CACHE_DIR}/ripgrep-${RIPGREP_VERSION}-aarch64-musl.tar.gz.sha256"
if [ ! -f "${RG_TAR}" ]; then
  echo "[2/5] Downloading BurntSushi/ripgrep ${RIPGREP_VERSION} (aarch64-musl)..."
  curl -fsSL --retry 3 -o "${RG_SHA}" \
    "https://github.com/BurntSushi/ripgrep/releases/download/${RIPGREP_VERSION}/ripgrep-${RIPGREP_VERSION}-aarch64-unknown-linux-musl.tar.gz.sha256"
  curl -fsSL --retry 3 -o "${RG_TAR}" \
    "https://github.com/BurntSushi/ripgrep/releases/download/${RIPGREP_VERSION}/ripgrep-${RIPGREP_VERSION}-aarch64-unknown-linux-musl.tar.gz"
  EXPECTED_RG="$(awk '{print $1}' "${RG_SHA}")"
  ACTUAL_RG="$(sha256sum "${RG_TAR}" | awk '{print $1}')"
  if [ -z "${EXPECTED_RG}" ] || [ "${EXPECTED_RG}" != "${ACTUAL_RG}" ]; then
    echo "ERROR: Ripgrep SHA-256 verification failed!"
    rm -f "${RG_TAR}"
    exit 1
  fi
  echo "  Verified Ripgrep SHA-256: ${ACTUAL_RG}"
else
  echo "[2/5] Using cached Ripgrep ${RIPGREP_VERSION} archive."
fi

mkdir -p "${WORK_DIR}/rg"
tar -xzf "${RG_TAR}" -C "${WORK_DIR}/rg"
RG_BIN="$(find "${WORK_DIR}/rg" -type f -name rg | head -n 1)"
cp "${RG_BIN}" "${JNI_DIR}/librg.so"
chmod 755 "${JNI_DIR}/librg.so"

# 3. Fetch Alpine Linux aarch64 APKINDEX and download pure musl runtime & CLI tools
echo "[3/5] Resolving Alpine ${ALPINE_BRANCH} aarch64 musl packages..."
APKINDEX_FILE="${WORK_DIR}/APKINDEX"
curl -fsSL --retry 3 "${ALPINE_MIRROR}/APKINDEX.tar.gz" | tar -xzO APKINDEX > "${APKINDEX_FILE}"

get_apk_version() {
  local pkg_name="$1"
  awk -v target="${pkg_name}" '
    /^P:/ { p=substr($0,3) }
    /^V:/ { v=substr($0,3) }
    /^$/  { if (p == target) { print v; exit } p=""; v="" }
  ' "${APKINDEX_FILE}"
}

download_and_extract_apk() {
  local pkg_name="$1"
  local dest_dir="$2"
  local ver
  ver="$(get_apk_version "${pkg_name}")"
  if [ -z "${ver}" ]; then
    echo "ERROR: Package '${pkg_name}' not found in Alpine ${ALPINE_BRANCH} aarch64 APKINDEX"
    exit 1
  fi
  local apk_file="${CACHE_DIR}/${pkg_name}-${ver}.apk"
  if [ ! -f "${apk_file}" ]; then
    echo "  Downloading ${pkg_name}-${ver}.apk..."
    curl -fsSL --retry 3 -o "${apk_file}" "${ALPINE_MIRROR}/${pkg_name}-${ver}.apk"
  fi
  mkdir -p "${dest_dir}"
  tar -xzf "${apk_file}" -C "${dest_dir}" 2>/dev/null || true
}

ALPINE_ROOT="${WORK_DIR}/alpine"
PACKAGES=(
  musl
  libstdc++
  libgcc
  busybox-static
  ca-certificates-bundle
  git
  libcurl
  libexpat
  pcre2
  zlib
  libssl3
  libcrypto3
  brotli-libs
  c-ares
  libidn2
  libunistring
  libpsl
  nghttp2-libs
  zstd-libs
)

for pkg in "${PACKAGES[@]}"; do
  download_and_extract_apk "${pkg}" "${ALPINE_ROOT}"
done

# 4. Stage executables and shared libraries into jniLibs/arm64-v8a/ with soname map
echo "[4/5] Staging ARM64 ELF executables and musl shared libraries..."
stage_file() {
  local src="$1"
  local dst_name="$2"
  if [ ! -f "${src}" ]; then
    echo "ERROR: Missing expected binary/library: ${src}"
    exit 1
  fi
  cp -L "${src}" "${JNI_DIR}/${dst_name}"
  chmod 755 "${JNI_DIR}/${dst_name}"
}

# Core musl dynamic linker and C++ runtime
stage_file "${ALPINE_ROOT}/lib/ld-musl-aarch64.so.1" "libld_musl.so"
STDCXX_SRC="$(find "${ALPINE_ROOT}/usr/lib" -maxdepth 1 -type f -name 'libstdc++.so.6.*' | head -n 1)"
stage_file "${STDCXX_SRC}" "libstdcxx.so"
stage_file "${ALPINE_ROOT}/usr/lib/libgcc_s.so.1" "libgcc_s.so"

# Static busybox and git executable
stage_file "${ALPINE_ROOT}/bin/busybox.static" "libbusybox.so"
stage_file "${ALPINE_ROOT}/usr/bin/git" "libgit_bin.so"

# CA certificates bundle
cp -L "${ALPINE_ROOT}/etc/ssl/certs/ca-certificates.crt" "${ASSETS_DIR}/cacert.pem"

# Stage all shared library dependencies for git and record soname -> jniLibs mapping
python3 - "${ALPINE_ROOT}" "${JNI_DIR}" "${ASSETS_DIR}/soname-map.json" <<'PY'
import json, os, re, shutil, sys

alpine_root, jni_dir, map_path = sys.argv[1], sys.argv[2], sys.argv[3]

soname_map = {
    "ld-musl-aarch64.so.1": "libld_musl.so",
    "libc.musl-aarch64.so.1": "libld_musl.so",
    "libstdc++.so.6": "libstdcxx.so",
    "libgcc_s.so.1": "libgcc_s.so",
}

target_prefixes = [
    "libcurl.so.4",
    "libexpat.so.1",
    "libpcre2-8.so.0",
    "libz.so.1",
    "libssl.so.3",
    "libcrypto.so.3",
    "libbrotlidec.so.1",
    "libbrotlicommon.so.1",
    "libcares.so.2",
    "libidn2.so.0",
    "libunistring.so.5",
    "libpsl.so.5",
    "libnghttp2.so.14",
    "libzstd.so.1",
]

search_dirs = [os.path.join(alpine_root, "usr", "lib"), os.path.join(alpine_root, "lib")]

for soname in target_prefixes:
    found = None
    for d in search_dirs:
        candidate = os.path.join(d, soname)
        if os.path.exists(candidate):
            found = os.path.realpath(candidate)
            break
    if not found or not os.path.isfile(found):
        raise SystemExit(f"ERROR: Could not resolve required shared library: {soname}")
    safe_base = re.sub(r"[^a-zA-Z0-9_]", "_", soname.split(".so")[0].removeprefix("lib"))
    jni_name = f"liboc_{safe_base}.so"
    dst = os.path.join(jni_dir, jni_name)
    shutil.copy2(found, dst)
    os.chmod(dst, 0o755)
    soname_map[soname] = jni_name

with open(map_path, "w", encoding="utf-8") as f:
    json.dump(soname_map, f, indent=2, sort_keys=True)
print(f"  Staged {len(soname_map)} soname mappings to {map_path}")
PY

# 5. Generate verified runtime-manifest.json
echo "[5/5] Generating runtime-manifest.json..."
python3 - "${JNI_DIR}" "${ASSETS_DIR}/runtime-manifest.json" "${OPENCODE_VERSION}" "${RIPGREP_VERSION}" "${ALPINE_BRANCH}" <<'PY'
import datetime, hashlib, json, os, sys

jni_dir, out_path, oc_ver, rg_ver, alpine_branch = sys.argv[1:6]
roles = {
    "libopencode_bin.so": f"OpenCode v{oc_ver} Core Server & AI Agent (ARM64 musl)",
    "libld_musl.so": "Alpine musl Dynamic Linker (ld-musl-aarch64.so.1)",
    "libstdcxx.so": "GNU C++ Standard Library (libstdc++.so.6)",
    "libgcc_s.so": "GCC Runtime Support Library (libgcc_s.so.1)",
    "librg.so": f"Ripgrep v{rg_ver} Code Search Engine (ARM64 static)",
    "libbusybox.so": "BusyBox POSIX Shell & Unix Coreutils (ARM64 static)",
    "libgit_bin.so": "Git Distributed Version Control CLI (ARM64 musl)",
}

binaries = []
total_bytes = 0
for fname in sorted(os.listdir(jni_dir)):
    fpath = os.path.join(jni_dir, fname)
    if not os.path.isfile(fpath) or not fname.endswith(".so"):
        continue
    size = os.path.getsize(fpath)
    total_bytes += size
    h = hashlib.sha256()
    with open(fpath, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    binaries.append({
        "name": fname,
        "role": roles.get(fname, "musl Shared Library Dependency"),
        "sizeBytes": size,
        "sha256": h.hexdigest(),
    })

manifest = {
    "bundled": True,
    "abi": "arm64-v8a",
    "opencodeVersion": oc_ver,
    "ripgrepVersion": rg_ver,
    "alpineBranch": alpine_branch,
    "totalSizeBytes": total_bytes,
    "builtAtUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "binaries": binaries,
}

with open(out_path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, indent=2)

print(f"=== Bundled {len(binaries)} ARM64 binaries ({total_bytes / (1024*1024):.1f} MB total) ===")
PY
