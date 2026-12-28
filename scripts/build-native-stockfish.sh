#!/usr/bin/env bash
# Builds the latest official Stockfish C++ binaries natively for Android (DroidFish style):
#   - Compiled with -DNNUE_EMBEDDING_OFF so each ABI binary stays ~1-1.5 MB
#   - Pairs SIMD-accelerated binaries (libstockfish.so) with safe fallbacks (libstockfish_nosimd.so)
#   - Downloads & SHA-256 verifies a single shared NNUE net (EvalFileDefaultName)
#   - Optionally bundles the single shared .nnue into app/src/main/assets/nnue/ (BUNDLE_NNUE=1)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
STOCKFISH_REF="${STOCKFISH_REF:-master}"
BUNDLE_NNUE="${BUNDLE_NNUE:-1}"
ANDROID_API="${ANDROID_API:-24}"
SRC_WORK="${STOCKFISH_WORK_DIR:-${TMPDIR:-/tmp}/duckchess-stockfish-src}"

detect_ndk() {
  if [ -n "${NDK_DIR:-}" ] && [ -d "$NDK_DIR/toolchains/llvm/prebuilt" ]; then
    echo "$NDK_DIR"
    return 0
  fi
  for cand in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}"; do
    if [ -n "$cand" ] && [ -d "$cand/toolchains/llvm/prebuilt" ]; then
      echo "$cand"
      return 0
    fi
  done
  local sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  if [ -d "$sdk_root/ndk" ]; then
    local latest
    latest="$(ls -d "$sdk_root"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
    if [ -n "$latest" ] && [ -d "$latest/toolchains/llvm/prebuilt" ]; then
      echo "$latest"
      return 0
    fi
  fi
  return 1
}

NDK_ROOT="$(detect_ndk || true)"
if [ -z "$NDK_ROOT" ]; then
  echo "ERROR: Android NDK not found. Set ANDROID_NDK_HOME or install NDK r27+ via sdkmanager." >&2
  exit 1
fi

HOST_TAG="$(ls "$NDK_ROOT/toolchains/llvm/prebuilt" | head -n 1)"
NDK_BIN="$NDK_ROOT/toolchains/llvm/prebuilt/$HOST_TAG/bin"
if [ ! -d "$NDK_BIN" ]; then
  echo "ERROR: NDK toolchain bin directory missing: $NDK_BIN" >&2
  exit 1
fi
export PATH="$NDK_BIN:$PATH"

rm -rf "$SRC_WORK"
echo "[duckchess] Cloning official-stockfish/Stockfish ($STOCKFISH_REF)..."
git clone --depth 1 --branch "$STOCKFISH_REF" https://github.com/official-stockfish/Stockfish.git "$SRC_WORK"

COMMIT_SHA="$(git -C "$SRC_WORK" rev-parse --short=8 HEAD)"
COMMIT_DATE="$(git -C "$SRC_WORK" show -s --date=format:'%Y%m%d' --format=%cd HEAD)"
ENGINE_NAME="Stockfish dev-${COMMIT_DATE}-${COMMIT_SHA}"
if [[ "$STOCKFISH_REF" == sf_* ]]; then
  ENGINE_NAME="Stockfish ${STOCKFISH_REF#sf_}"
fi

cd "$SRC_WORK/src"
echo "[duckchess] Fetching & SHA-256 verifying official NNUE network..."
make net

NNUE_FILE="$(grep -E '#define[[:space:]]+EvalFileDefaultName' evaluate.h | sed -E 's/.*"([^"]+)".*/\1/' | head -n 1)"
if [ -z "$NNUE_FILE" ] || [ ! -f "$NNUE_FILE" ]; then
  echo "ERROR: Failed to locate EvalFileDefaultName ($NNUE_FILE)" >&2
  exit 1
fi

if command -v sha256sum >/dev/null 2>&1; then
  NNUE_FULL_SHA="$(sha256sum "$NNUE_FILE" | awk '{print $1}')"
else
  NNUE_FULL_SHA="$(shasum -a 256 "$NNUE_FILE" | awk '{print $1}')"
fi
NNUE_PREFIX_SHA="${NNUE_FULL_SHA:0:12}"
NNUE_SIZE_BYTES="$(wc -c < "$NNUE_FILE" | tr -d '[:space:]')"

echo "[duckchess] NNUE: $NNUE_FILE ($NNUE_SIZE_BYTES bytes, sha256=$NNUE_FULL_SHA)"

JOBS=4
if command -v nproc >/dev/null 2>&1; then
  JOBS="$(nproc)"
fi

EXTRA_CXX="-DNNUE_EMBEDDING_OFF -fPIE"
EXTRA_LD="-pie -Wl,-z,max-page-size=16384 -Wno-unused-command-line-argument"

build_target() {
  local sf_arch="$1"
  local abi="$2"
  local out_name="$3"
  local comp_cxx="$4"
  local out_dir="$REPO_ROOT/app/src/main/jniLibs/$abi"

  echo "[duckchess] Building $abi/$out_name (ARCH=$sf_arch, CXX=$comp_cxx)..."
  make clean >/dev/null 2>&1 || true
  make -j"$JOBS" build ARCH="$sf_arch" COMP=ndk COMPCXX="$comp_cxx" EXTRACXXFLAGS="$EXTRA_CXX" EXTRALDFLAGS="$EXTRA_LD"
  make strip ARCH="$sf_arch" COMP=ndk COMPCXX="$comp_cxx"
  mkdir -p "$out_dir"
  cp stockfish "$out_dir/$out_name"
  chmod 755 "$out_dir/$out_name"
}

build_target armv8-dotprod       arm64-v8a   libstockfish.so        "aarch64-linux-android${ANDROID_API}-clang++"
build_target armv8               arm64-v8a   libstockfish_nosimd.so "aarch64-linux-android${ANDROID_API}-clang++"
build_target armv7-neon          armeabi-v7a libstockfish.so        "armv7a-linux-androideabi${ANDROID_API}-clang++"
build_target armv7               armeabi-v7a libstockfish_nosimd.so "armv7a-linux-androideabi${ANDROID_API}-clang++"
build_target x86-64-sse41-popcnt x86_64      libstockfish.so        "x86_64-linux-android${ANDROID_API}-clang++"
build_target x86-64              x86_64      libstockfish_nosimd.so "x86_64-linux-android${ANDROID_API}-clang++"

META_PATH="$REPO_ROOT/app/src/main/assets/engine/native-meta.json"
mkdir -p "$(dirname "$META_PATH")"
cat > "$META_PATH" <<EOF
{
  "engineName": "${ENGINE_NAME}",
  "commit": "${COMMIT_SHA}",
  "nnueFile": "${NNUE_FILE}",
  "nnuePrefixSha256": "${NNUE_PREFIX_SHA}",
  "nnueFullSha256": "${NNUE_FULL_SHA}",
  "nnueSizeBytes": ${NNUE_SIZE_BYTES},
  "nnueEmbedded": false
}
EOF

NNUE_ASSET_DIR="$REPO_ROOT/app/src/main/assets/nnue"
rm -rf "$NNUE_ASSET_DIR"
if [ "$BUNDLE_NNUE" = "1" ]; then
  mkdir -p "$NNUE_ASSET_DIR"
  cp "$NNUE_FILE" "$NNUE_ASSET_DIR/$NNUE_FILE"
  echo "[duckchess] Bundled shared NNUE into assets/nnue/$NNUE_FILE"
else
  echo "[duckchess] BUNDLE_NNUE=0 -> skipped assets/nnue (Lite Native APK mode)"
fi

rm -rf "$SRC_WORK"
echo "[duckchess] Done! Native binaries in app/src/main/jniLibs:"
ls -lh "$REPO_ROOT"/app/src/main/jniLibs/*/*.so
