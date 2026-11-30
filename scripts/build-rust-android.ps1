$ErrorActionPreference = "Stop"

$RepoRoot = Split-Path -Parent $PSScriptRoot
$ManifestPath = Join-Path $RepoRoot "native\dsp\Cargo.toml"
$JniLibsRoot = Join-Path $RepoRoot "audio\engine\src\main\jniLibs"

$SdkRoot = $env:ANDROID_SDK_ROOT
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SdkRoot) { $SdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk" }

$NdkRoot = $env:ANDROID_NDK_HOME
if (-not $NdkRoot) {
    $NdkDir = Join-Path $SdkRoot "ndk"
    if (Test-Path $NdkDir) {
        $LatestNdk = Get-ChildItem $NdkDir -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($LatestNdk) { $NdkRoot = $LatestNdk.FullName }
    }
}

if (-not $NdkRoot -or -not (Test-Path $NdkRoot)) {
    throw "Android NDK nao encontrado. Defina ANDROID_NDK_HOME ou instale via SDK Manager."
}

$ToolchainBin = Join-Path $NdkRoot "toolchains\llvm\prebuilt\windows-x86_64\bin"
if (-not (Test-Path $ToolchainBin)) {
    throw "Toolchain LLVM do NDK nao encontrado em $ToolchainBin"
}

$ArPath = Join-Path $ToolchainBin "llvm-ar.exe"
$Aarch64Clang = Join-Path $ToolchainBin "aarch64-linux-android31-clang.cmd"
$X8664Clang = Join-Path $ToolchainBin "x86_64-linux-android31-clang.cmd"

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $Aarch64Clang
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_AR = $ArPath
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384"

$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = $X8664Clang
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_AR = $ArPath
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384"

Write-Host "[SLT-DSP] Compilando slt-dsp-jni para arm64-v8a (aarch64-linux-android)..."
cargo build --manifest-path $ManifestPath -p slt-dsp-jni --release --target aarch64-linux-android

Write-Host "[SLT-DSP] Compilando slt-dsp-jni para x86_64 (x86_64-linux-android)..."
cargo build --manifest-path $ManifestPath -p slt-dsp-jni --release --target x86_64-linux-android

$Arm64Out = Join-Path $JniLibsRoot "arm64-v8a"
$X64Out = Join-Path $JniLibsRoot "x86_64"
New-Item -ItemType Directory -Force -Path $Arm64Out | Out-Null
New-Item -ItemType Directory -Force -Path $X64Out | Out-Null

Copy-Item (Join-Path $RepoRoot "native\dsp\target\aarch64-linux-android\release\libslt_dsp_jni.so") (Join-Path $Arm64Out "libslt_dsp_jni.so") -Force
Copy-Item (Join-Path $RepoRoot "native\dsp\target\x86_64-linux-android\release\libslt_dsp_jni.so") (Join-Path $X64Out "libslt_dsp_jni.so") -Force

Write-Host "[SLT-DSP] Bibliotecas JNI copiadas com sucesso para $JniLibsRoot"
