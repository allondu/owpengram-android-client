#!/usr/bin/env bash
# Build the optional redFlag Rust wake engine for every Android ABI.
# Uses the shared prebuild environment (ABIS, API, ANDROID_NDK_HOME, LIB_DIR).
# The crate has no dependencies, so no registry access is needed.

set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/common.sh"

require_ndk
require_command cargo

CRATE_DIR="$JNI_DIR/redflag"
MANIFEST="$CRATE_DIR/Cargo.toml"
BUILD_DIR="${REDFLAG_BUILD_DIR:-$CRATE_DIR/target}"
if [[ ! -f "$MANIFEST" ]]; then
    echo "ERROR: redFlag crate not found: $MANIFEST" >&2
    exit 1
fi
mkdir -p "$BUILD_DIR"
BUILD_DIR="$(cd "$BUILD_DIR" && pwd)"
mkdir -p "$LIB_DIR"
LIB_DIR="$(cd "$LIB_DIR" && pwd)"

export CARGO_INCREMENTAL=0
export CARGO_BUILD_JOBS="${JOBS:-1}"
export SOURCE_DATE_EPOCH=1
export TZ=UTC
export LC_ALL=C

rust_target_for_abi() {
    case "$1" in
        arm64-v8a) echo aarch64-linux-android ;;
        armeabi-v7a) echo armv7-linux-androideabi ;;
        x86_64) echo x86_64-linux-android ;;
        x86) echo i686-linux-android ;;
        *) echo "ERROR: unsupported ABI: $1" >&2; return 1 ;;
    esac
}

for abi in $ABIS; do
    target="$(rust_target_for_abi "$abi")"
    # NDK names its ARMv7 compiler armv7a, while Rust calls the target armv7.
    case "$abi" in
        armeabi-v7a) clang_prefix=armv7a-linux-androideabi ;;
        *) clang_prefix="$target" ;;
    esac
    linker="$NDK_TOOLCHAIN/bin/${clang_prefix}${API}-clang"
    if [[ ! -x "$linker" ]]; then
        echo "ERROR: Android compiler not found: $linker" >&2
        exit 1
    fi
    target_key="$(echo "$target" | tr '[:lower:]-' '[:upper:]_')"
    cc_key="${target//-/_}"

    echo "Building redFlag: $abi ($target, API $API)"
    env "CARGO_TARGET_${target_key}_LINKER=$linker" \
        "CC_${cc_key}=$linker" \
        "AR_${cc_key}=$NDK_TOOLCHAIN/bin/llvm-ar" \
        cargo build --manifest-path "$MANIFEST" \
        --target-dir "$BUILD_DIR" --locked --release --lib \
        --target "$target" --no-default-features

    artifact="$BUILD_DIR/$target/release/libowpengram_redflag.a"
    if [[ ! -f "$artifact" ]]; then
        echo "ERROR: Cargo did not emit $artifact" >&2
        exit 1
    fi
    destination="$(abi_output_dir "$abi")/libowpengram_redflag.a"
    mkdir -p "$(dirname "$destination")"
    cp "$artifact" "$destination"
    chmod 0644 "$destination"
    finalize_archive "$destination"
    echo "Wrote $destination"
done

echo "redFlag Rust wake engine archives are ready."
