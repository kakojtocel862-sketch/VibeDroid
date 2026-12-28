#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# VibeDroid binary fetcher
#
# Downloads everything the app needs at build time:
#   1. Bun for Android aarch64        -> app/src/main/jniLibs/arm64-v8a/libbun.so
#   2. Termux PRoot + loader          -> libproot.so, libproot-loader.so
#   3. Termux libtalloc               -> libtalloc.so
#   4. Termux libandroid-shmem        -> libandroid-shmem.so
#   5. OpenCode server bundle         -> app/src/main/assets/opencode/
#
# Requirements on the build machine: curl, unzip, tar, ar (or dpkg-deb),
# and Bun (https://bun.sh) for step 5. Python 3 is only needed for the
# optional ELF sanity check.
#
# Usage:
#   scripts/fetch-binaries.sh                 # fetch everything
#   scripts/fetch-binaries.sh --skip-opencode # native binaries only
#   scripts/fetch-binaries.sh --skip-native   # OpenCode bundle only
#   scripts/fetch-binaries.sh --force         # ignore existing files
# ---------------------------------------------------------------------------
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_DIR="$ROOT_DIR/app/src/main"
JNI_DIR="$APP_DIR/jniLibs/arm64-v8a"
ASSETS_OPENCODE_DIR="$APP_DIR/assets/opencode"
WORK_DIR="${TMPDIR:-/tmp}/vibedroid-fetch"
mkdir -p "$WORK_DIR"

BUN_VERSION="${BUN_VERSION:-bun-v1.5.0}"
PROOT_VERSION="${PROOT_VERSION:-5.1.107.106}"
TALLOC_VERSION="${TALLOC_VERSION:-2.6.0}"
SHMEM_VERSION="${SHMEM_VERSION:-0.7}"
TERMUX_BASE="${TERMUX_BASE:-https://packages.termux.dev/apt/termux-main/pool/main}"
OPENCODE_REPO="${OPENCODE_REPO:-anomalyco/opencode}"
OPENCODE_TAG="${OPENCODE_TAG:-v1.19.6}"

SKIP_OPENCODE=0
SKIP_NATIVE=0
FORCE=0
for arg in "$@"; do
  case "$arg" in
    --skip-opencode) SKIP_OPENCODE=1 ;;
    --skip-native) SKIP_NATIVE=1 ;;
    --force) FORCE=1 ;;
    -h|--help)
      sed -n '2,28p' "$0"
      exit 0
      ;;
    *)
      echo "Unknown option: $arg" >&2
      exit 2
      ;;
  esac
done

log() { printf '[fetch-binaries] %s\n' "$*"; }
die() { printf '[fetch-binaries] ERROR: %s\n' "$*" >&2; exit 1; }

need_cmd() {
  command -v "$1" >/dev/null 2>&1 || die "Required command not found: $1"
}

download() {
  local url="$1"
  local dest="$2"
  if [ -s "$dest" ] && [ "$FORCE" -eq 0 ]; then
    log "Cached $(basename "$dest")"
    return 0
  fi
  log "Downloading $url"
  curl -fL --retry 3 --retry-delay 2 --connect-timeout 20 -o "$dest.part" "$url"
  mv "$dest.part" "$dest"
}

# Extracts a .deb archive into <dir> without requiring dpkg-deb.
extract_deb() {
  local deb="$1"
  local dir="$2"
  rm -rf "$dir"
  mkdir -p "$dir"
  if command -v dpkg-deb >/dev/null 2>&1; then
    dpkg-deb -x "$deb" "$dir"
    return 0
  fi
  need_cmd ar
  need_cmd tar
  local tmp
  tmp="$(mktemp -d "${TMPDIR:-/tmp}/vibedroid-deb.XXXXXX")"
  (
    cd "$tmp"
    ar x "$deb"
    local data
    data="$(ls data.tar.* 2>/dev/null | head -n 1)"
    [ -n "$data" ] || die "No data.tar.* inside $deb"
    tar -xf "$data" -C "$dir"
  )
  rm -rf "$tmp"
}

verify_elf_aarch64() {
  local file="$1"
  [ -s "$file" ] || die "Missing output file: $file"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$file" <<'PY'
import sys
path = sys.argv[1]
with open(path, "rb") as fh:
    header = fh.read(20)
if len(header) < 20 or header[:4] != b"\x7fELF":
    sys.exit(f"Not an ELF file: {path}")
if header[4] != 2 or header[5] != 1:
    sys.exit(f"Expected 64-bit little-endian ELF: {path}")
machine = int.from_bytes(header[18:20], "little")
if machine != 183:
    sys.exit(f"Expected aarch64 ELF (machine 183), got {machine}: {path}")
PY
  fi
  chmod 0755 "$file"
}

install_elf() {
  local src="$1"
  local dst="$2"
  mkdir -p "$(dirname "$dst")"
  cp -f "$src" "$dst"
  verify_elf_aarch64 "$dst"
  log "Installed $(basename "$dst") ($(wc -c < "$dst" | tr -d ' ') bytes)"
}

# The Termux libtalloc package ships libtalloc.so with SONAME/NEEDED libtalloc.so.2.
# Android's nativeLibraryDir is read-only, so we cannot add a libtalloc.so.2 symlink
# there. Patch PRoot's DT_NEEDED string to the packaged file name instead, keeping
# the replacement the same byte length (NUL padded).
patch_proot_talloc_needed() {
  local file="$1"
  [ -s "$file" ] || die "Missing PRoot binary: $file"
  need_cmd python3
  python3 - "$file" <<'PY'
import sys
path = sys.argv[1]
with open(path, "rb") as fh:
    data = fh.read()
old = b"libtalloc.so.2\x00"
new = b"libtalloc.so\x00\x00\x00"
count = data.count(old)
if count == 1:
    with open(path, "wb") as fh:
        fh.write(data.replace(old, new))
    print("[fetch-binaries] Patched libproot.so DT_NEEDED: libtalloc.so.2 -> libtalloc.so")
elif count == 0 and data.count(b"libtalloc.so\x00") >= 1:
    print("[fetch-binaries] libproot.so already patched for libtalloc.so")
else:
    sys.exit(f"Unexpected libtalloc DT_NEEDED occurrences in {path}: {count}")
PY
  chmod 0755 "$file"
}

# ---------------------------------------------------------------------------
# Native binaries
# ---------------------------------------------------------------------------
fetch_native() {
  need_cmd curl
  need_cmd unzip
  need_cmd tar
  mkdir -p "$JNI_DIR"

  # 1. Bun for Android (the zip contains a single "bun" executable).
  local bun_zip="$WORK_DIR/bun-linux-aarch64-android-${BUN_VERSION}.zip"
  download "https://github.com/oven-sh/bun/releases/download/${BUN_VERSION}/bun-linux-aarch64-android.zip" "$bun_zip"
  if [ "$FORCE" -eq 1 ] || [ ! -s "$JNI_DIR/libbun.so" ]; then
    local bun_out="$WORK_DIR/bun-${BUN_VERSION}"
    rm -rf "$bun_out"
    mkdir -p "$bun_out"
    unzip -q -o "$bun_zip" -d "$bun_out"
    local bun_bin
    bun_bin="$(find "$bun_out" -type f -name bun | head -n 1)"
    [ -n "$bun_bin" ] || die "bun executable not found inside $bun_zip"
    install_elf "$bun_bin" "$JNI_DIR/libbun.so"
  else
    log "libbun.so already present (use --force to replace)"
  fi

  # 2. Termux PRoot package: usr/bin/proot + usr/libexec/proot/loader.
  local proot_deb="$WORK_DIR/proot_${PROOT_VERSION}_aarch64.deb"
  download "${TERMUX_BASE}/p/proot/proot_${PROOT_VERSION}_aarch64.deb" "$proot_deb"
  local proot_dir="$WORK_DIR/proot-extract"
  if [ "$FORCE" -eq 1 ] || [ ! -s "$JNI_DIR/libproot.so" ] || [ ! -s "$JNI_DIR/libproot-loader.so" ]; then
    extract_deb "$proot_deb" "$proot_dir"
    local proot_bin
    proot_bin="$(find "$proot_dir" -type f -path '*/usr/bin/proot' | head -n 1)"
    [ -n "$proot_bin" ] || die "usr/bin/proot not found in proot package"
    install_elf "$proot_bin" "$JNI_DIR/libproot.so"
    local loader_bin
    loader_bin="$(find "$proot_dir" -type f -path '*/usr/libexec/proot/loader' | head -n 1)"
    [ -n "$loader_bin" ] || die "usr/libexec/proot/loader not found in proot package"
    install_elf "$loader_bin" "$JNI_DIR/libproot-loader.so"
  else
    log "PRoot binaries already present (use --force to replace)"
  fi
  patch_proot_talloc_needed "$JNI_DIR/libproot.so"

  # 3. Termux libtalloc (real file behind the libtalloc.so.2 symlink).
  local talloc_deb="$WORK_DIR/libtalloc_${TALLOC_VERSION}_aarch64.deb"
  download "${TERMUX_BASE}/libt/libtalloc/libtalloc_${TALLOC_VERSION}_aarch64.deb" "$talloc_deb"
  if [ "$FORCE" -eq 1 ] || [ ! -s "$JNI_DIR/libtalloc.so" ]; then
    local talloc_dir="$WORK_DIR/talloc-extract"
    extract_deb "$talloc_deb" "$talloc_dir"
    local talloc_bin
    talloc_bin="$(find "$talloc_dir" -type f -name 'libtalloc.so*' | sort | tail -n 1)"
    [ -n "$talloc_bin" ] || die "libtalloc.so not found in libtalloc package"
    install_elf "$talloc_bin" "$JNI_DIR/libtalloc.so"
  else
    log "libtalloc.so already present (use --force to replace)"
  fi

  # 4. Termux libandroid-shmem (needed by PRoot for shared memory syscalls).
  local shmem_deb="$WORK_DIR/libandroid-shmem_${SHMEM_VERSION}_aarch64.deb"
  download "${TERMUX_BASE}/liba/libandroid-shmem/libandroid-shmem_${SHMEM_VERSION}_aarch64.deb" "$shmem_deb"
  if [ "$FORCE" -eq 1 ] || [ ! -s "$JNI_DIR/libandroid-shmem.so" ]; then
    local shmem_dir="$WORK_DIR/shmem-extract"
    extract_deb "$shmem_deb" "$shmem_dir"
    local shmem_bin
    shmem_bin="$(find "$shmem_dir" -type f -name 'libandroid-shmem.so*' | sort | tail -n 1)"
    [ -n "$shmem_bin" ] || die "libandroid-shmem.so not found in libandroid-shmem package"
    install_elf "$shmem_bin" "$JNI_DIR/libandroid-shmem.so"
  else
    log "libandroid-shmem.so already present (use --force to replace)"
  fi

  cat > "$JNI_DIR/README.txt" <<EOF
Generated by scripts/fetch-binaries.sh — do not commit large binaries.
  libbun.so             Bun ${BUN_VERSION} for Android aarch64
  libproot.so           Termux PRoot ${PROOT_VERSION} (patched to need libtalloc.so)
  libproot-loader.so    Termux PRoot loader
  libtalloc.so          Termux libtalloc ${TALLOC_VERSION}
  libandroid-shmem.so   Termux libandroid-shmem ${SHMEM_VERSION}
  libvibedroid-exec.so  Native exec wrapper (committed; built by scripts/build-exec-wrapper.sh)
EOF
}

# ---------------------------------------------------------------------------
# OpenCode server bundle
# ---------------------------------------------------------------------------
fetch_opencode() {
  need_cmd curl
  need_cmd tar
  need_cmd bun

  mkdir -p "$ASSETS_OPENCODE_DIR"
  local src_dir="$WORK_DIR/opencode-${OPENCODE_TAG}"
  local tarball="$WORK_DIR/opencode-${OPENCODE_TAG}.tar.gz"

  if [ ! -d "$src_dir/packages/opencode" ] || [ "$FORCE" -eq 1 ]; then
    download "https://codeload.github.com/${OPENCODE_REPO}/tar.gz/refs/tags/${OPENCODE_TAG}" "$tarball"
    rm -rf "$src_dir"
    mkdir -p "$src_dir"
    tar -xzf "$tarball" -C "$src_dir" --strip-components=1
  fi

  log "Installing OpenCode dependencies with host Bun ($(bun --version))"
  if ! (cd "$src_dir" && BUN_INSTALL_CACHE_DIR="$WORK_DIR/bun-cache" bun install --frozen-lockfile); then
    log "Retrying dependency install without lifecycle scripts"
    (cd "$src_dir" && BUN_INSTALL_CACHE_DIR="$WORK_DIR/bun-cache" bun install --ignore-scripts)
  fi

  # Optional models.dev snapshot so the server works offline on first start.
  local models_json="$WORK_DIR/models-api.json"
  local models_url="${MODELS_DEV_URL:-https://models.opencode.ai/api.json}"
  if [ ! -s "$models_json" ] || [ "$FORCE" -eq 1 ]; then
    log "Downloading models.dev snapshot"
    curl -fsSL --retry 2 --max-time 60 -o "$models_json.part" "$models_url" && mv "$models_json.part" "$models_json" || {
      rm -f "$models_json.part"
      log "Warning: models.dev snapshot unavailable, continuing without embedded models"
      models_json=""
    }
  fi

  local readme_backup="$WORK_DIR/opencode-readme.md"
  rm -f "$readme_backup"
  if [ -f "$ASSETS_OPENCODE_DIR/README.md" ]; then
    cp "$ASSETS_OPENCODE_DIR/README.md" "$readme_backup"
  fi

  local build_script="$WORK_DIR/build-opencode.ts"
  cat > "$build_script" <<'TS'
import path from "path"

const repoRoot = process.env.OPENCODE_REPO_ROOT
const outdir = process.env.OPENCODE_OUT_DIR
const versionTag = process.env.OPENCODE_VERSION_TAG ?? "0.0.0"
const modelsPath = process.env.MODELS_DEV_API_JSON
if (!repoRoot || !outdir) {
  console.error("Missing OPENCODE_REPO_ROOT or OPENCODE_OUT_DIR")
  process.exit(1)
}
const models = modelsPath && (await Bun.file(modelsPath).exists())
  ? await Bun.file(modelsPath).text()
  : undefined

const entrypoint = path.join(repoRoot, "packages/opencode/src/index.ts")
const result = await Bun.build({
  entrypoints: [entrypoint],
  target: "bun",
  outdir,
  // Optional platform-specific native packages are not needed by the headless
  // server; leaving them external keeps the bundle portable across hosts.
  external: ["@opentui/core-*", "@parcel/watcher-*", "@ff-labs/fff-bun-*", "node-gyp"],
  define: {
    OPENCODE_VERSION: JSON.stringify(versionTag.replace(/^v/, "")),
    OPENCODE_CHANNEL: JSON.stringify("latest"),
    ...(models ? { OPENCODE_MODELS_DEV: models } : {}),
  },
})
if (!result.success) {
  for (const log of result.logs) console.error(log)
  process.exit(1)
}
console.log(`Bundled ${result.outputs.length} files to ${outdir}`)
TS

  rm -rf "$ASSETS_OPENCODE_DIR"
  mkdir -p "$ASSETS_OPENCODE_DIR"

  log "Bundling OpenCode server for Bun (${OPENCODE_TAG})"
  (
    cd "$src_dir/packages/opencode"
    OPENCODE_REPO_ROOT="$src_dir" \
      OPENCODE_OUT_DIR="$ASSETS_OPENCODE_DIR" \
      OPENCODE_VERSION_TAG="$OPENCODE_TAG" \
      MODELS_DEV_API_JSON="$models_json" \
      bun run "$build_script"
  )

  if [ ! -s "$ASSETS_OPENCODE_DIR/index.js" ] && \
     [ ! -s "$ASSETS_OPENCODE_DIR/entrypoint.js" ] && \
     [ ! -s "$ASSETS_OPENCODE_DIR/dist/index.js" ]; then
    die "OpenCode bundle was not created in $ASSETS_OPENCODE_DIR"
  fi

  if [ -f "$readme_backup" ]; then
    cp "$readme_backup" "$ASSETS_OPENCODE_DIR/README.md"
  fi
  echo "${OPENCODE_TAG}" > "$ASSETS_OPENCODE_DIR/VERSION.txt"
  log "OpenCode ${OPENCODE_TAG} bundle installed into app/src/main/assets/opencode/"
}

if [ "$SKIP_NATIVE" -eq 0 ]; then
  fetch_native
fi
if [ "$SKIP_OPENCODE" -eq 0 ]; then
  fetch_opencode
fi

log "Done."
