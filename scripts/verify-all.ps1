$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $RepoRoot

Write-Host "=== 1/4 Formatacao e Clippy Rust ==="
cargo fmt --manifest-path native/dsp/Cargo.toml --all -- --check
cargo clippy --manifest-path native/dsp/Cargo.toml --workspace --all-targets -- -D warnings

Write-Host "=== 2/4 Testes unitarios e fixtures Rust ==="
cargo test --manifest-path native/dsp/Cargo.toml --workspace

Write-Host "=== 3/4 Build JNI Android (arm64-v8a + x86_64, 16KB page size) ==="
& (Join-Path $PSScriptRoot "build-rust-android.ps1")

Write-Host "=== 4/4 Gradle Lint, Unit Tests e APKs ==="
.\gradlew.bat lint testDebugUnitTest assembleDebug :receiver:assembleDebug
