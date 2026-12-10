#!/usr/bin/env bash
# Cross-compile the Rust core for Android and drop the .so into jniLibs.
#
# Called by Gradle (task `buildRustCore`) and by CI. Everything it needs comes
# from the Android SDK/NDK, so it behaves the same on a laptop and on a runner.
#
#   ./scripts/build-rust.sh [--debug]
#
# Requires: rustup targets, NDK 27.x, cargo. Skips quietly (exit 0) when the Rust
# toolchain is missing, so a Java-only build still works for contributors who only
# touch the UI — but then the app reports "core unavailable" at runtime.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_DIR="$REPO_ROOT/core"
JNI_DIR="$REPO_ROOT/app/src/main/jniLibs"
PROFILE="release"
CARGO_FLAGS=(--release)

if [[ "${1:-}" == "--debug" ]]; then
  PROFILE="debug"
  CARGO_FLAGS=()
fi

# NDK discovery: env var, then the standard SDK layout, then the newest version.
find_ndk() {
  if [[ -n "${ANDROID_NDK_HOME:-}" && -d "$ANDROID_NDK_HOME" ]]; then
    echo "$ANDROID_NDK_HOME"; return
  fi
  if [[ -n "${ANDROID_NDK_ROOT:-}" && -d "$ANDROID_NDK_ROOT" ]]; then
    echo "$ANDROID_NDK_ROOT"; return
  fi
  local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
  if [[ -n "$sdk" && -d "$sdk/ndk" ]]; then
    local newest
    newest="$(ls -1 "$sdk/ndk" | sort -V | tail -1)"
    if [[ -n "$newest" && -d "$sdk/ndk/$newest" ]]; then
      echo "$sdk/ndk/$newest"; return
    fi
  fi
  return 1
}

if ! command -v cargo >/dev/null 2>&1; then
  echo "build-rust: cargo not found, skipping native core" >&2
  exit 0
fi

NDK="$(find_ndk || true)"
if [[ -z "$NDK" ]]; then
  echo "build-rust: Android NDK not found (set ANDROID_NDK_HOME); skipping native core" >&2
  exit 0
fi

HOST_TAG="linux-x86_64"
if [[ "$(uname -s)" == "Darwin" ]]; then
  HOST_TAG="darwin-x86_64"
fi

TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
if [[ ! -d "$TOOLCHAIN" ]]; then
  echo "build-rust: NDK toolchain missing at $TOOLCHAIN" >&2
  exit 1
fi

# API level must match minSdk in app/build.gradle.kts.
API=23

declare -A TARGETS=(
  [arm64-v8a]="aarch64-linux-android"
  [x86_64]="x86_64-linux-android"
)

export PATH="$TOOLCHAIN/bin:$PATH"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/bin/aarch64-linux-android$API-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$TOOLCHAIN/bin/x86_64-linux-android$API-clang"
export CC_aarch64_linux_android="$TOOLCHAIN/bin/aarch64-linux-android$API-clang"
export CC_x86_64_linux_android="$TOOLCHAIN/bin/x86_64-linux-android$API-clang"
export AR_aarch64_linux_android="$TOOLCHAIN/bin/llvm-ar"
export AR_x86_64_linux_android="$TOOLCHAIN/bin/llvm-ar"

mkdir -p "$JNI_DIR"

for abi in "${!TARGETS[@]}"; do
  target="${TARGETS[$abi]}"
  echo "build-rust: $abi -> $target ($PROFILE)"

  if ! rustup target list --installed 2>/dev/null | grep -qx "$target"; then
    echo "build-rust: installing rust target $target" >&2
    rustup target add "$target"
  fi

  ( cd "$CORE_DIR" && cargo build "${CARGO_FLAGS[@]}" --target "$target" --lib )

  out="$JNI_DIR/$abi"
  mkdir -p "$out"
  cp "$CORE_DIR/target/$target/$PROFILE/libwebmcp_core.so" "$out/libwebmcp_core.so"
  echo "build-rust: wrote $out/libwebmcp_core.so ($(du -h "$out/libwebmcp_core.so" | cut -f1))"
done

# Keep the packaged catalog in sync with the Rust registry on every build.
if command -v cargo >/dev/null 2>&1; then
  ( cd "$CORE_DIR" && cargo run -q --bin webmcp-gen-tools -- "$REPO_ROOT/app/src/main/assets/mcp/tools.json" )
fi

echo "build-rust: done"
