# Licenças de Software e SBOM Resumido — SLT Audio Hub

O código-fonte autoral do **SLT Audio Hub** é licenciado sob **MIT License** ([LICENSE](../LICENSE)).

## Dependências de código aberto utilizadas

### Ecossistema Android / Kotlin (Apache License 2.0)
- **Kotlin Standard Library, Coroutines & Serialization** (`org.jetbrains.kotlin`, `org.jetbrains.kotlinx`) — Apache-2.0
- **AndroidX Core, Lifecycle, Activity, Navigation, Room, DataStore** (`androidx.*`) — Apache-2.0
- **Jetpack Compose & Material 3** (`androidx.compose.*`) — Apache-2.0
- **AndroidX Media3 (ExoPlayer & MediaSession)** (`androidx.media3:*`) — Apache-2.0
- **JUnit 4** (`junit:junit`, escopo exclusivo de teste) — EPL-1.0

### Ecossistema Rust (`native/dsp`)
- **`slt-dsp`** (crate autoral puro para FFT radix-2, correlação cruzada, estimador robusto MAD, linha de atraso Lagrange, biquad Linkwitz-Riley, resampler fracionário, limiter e Motion Surround) — MIT (zero dependências externas de áudio GPL/LGPL)
- **`slt-dsp-jni`** — utiliza a crate **`jni` (`0.21`)**, licenciada sob **MIT OR Apache-2.0**

## Conformidade de mídia e propriedade intelectual
- Nenhum arquivo musical comercial protegido por direitos autorais é empacotado no repositório ou nos APKs; todos os sinais de teste (chirp logarítmico, alternância estéreo L/R e progressão harmônica sintética de teste) são gerados matematicamente em tempo de execução pelo próprio aplicativo.
- Nenhum código GPL contaminante ou FFmpeg completo é embarcado.
