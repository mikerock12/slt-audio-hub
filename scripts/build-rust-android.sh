#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MANIFEST_PATH="${REPO_ROOT}/native/dsp/Cargo.toml"
JNILIBS_ROOT="${REPO_ROOT}/audio/engine/src/main/jniLibs"

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"

if [[ -z "${NDK_ROOT}" && -n "${SDK_ROOT}" && -d "${SDK_ROOT}/ndk" ]]; then
  NDK_ROOT="$(find "${SDK_ROOT}/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
fi

if [[ -z "${NDK_ROOT}" || ! -d "${NDK_ROOT}" ]]; then
  echo "Erro: Android NDK nao encontrado." >&2
  exit 1
fi

HOST_TAG="linux-x86_64"
if [[ "$(uname -s)" == "Darwin" ]]; then
  HOST_TAG="darwin-x86_64"
fi

TOOLCHAIN_BIN="${NDK_ROOT}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${TOOLCHAIN_BIN}/aarch64-linux-android31-clang"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="${TOOLCHAIN_BIN}/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"

export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="${TOOLCHAIN_BIN}/x86_64-linux-android31-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_AR="${TOOLCHAIN_BIN}/llvm-ar"
export CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"

echo "[SLT-DSP] Compilando slt-dsp-jni para arm64-v8a..."
cargo build --manifest-path "${MANIFEST_PATH}" -p slt-dsp-jni --release --target aarch64-linux-android

echo "[SLT-DSP] Compilando slt-dsp-jni para x86_64..."
cargo build --manifest-path "${MANIFEST_PATH}" -p slt-dsp-jni --release --target x86_64-linux-android

mkdir -p "${JNILIBS_ROOT}/arm64-v8a" "${JNILIBS_ROOT}/x86_64"
cp "${REPO_ROOT}/native/dsp/target/aarch64-linux-android/release/libslt_dsp_jni.so" "${JNILIBS_ROOT}/arm64-v8a/libslt_dsp_jni.so"
cp "${REPO_ROOT}/native/dsp/target/x86_64-linux-android/release/libslt_dsp_jni.so" "${JNILIBS_ROOT}/x86_64/libslt_dsp_jni.so"

echo "[SLT-DSP] Bibliotecas JNI copiadas com sucesso para ${JNILIBS_ROOT}"
