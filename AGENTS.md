# AGENTS.md — Diretrizes de Engenharia para Agentes (SLT Audio Hub)

## 1. Missão e hierarquia de prioridades
O **SLT Audio Hub** (`br.com.smellsliketech.audiohub`) transforma um aparelho Android (prioridade de bancada: **POCO X7 Pro / HyperOS**) em uma central de som multicaixas sem exigir ecossistema proprietário fechado.

Ordem estrita de prioridades (revisão 2.0 da especificação):
1. **P0 — Diagnóstico e compartilhamento nativo:** comprovar fisicamente duas ou mais caixas reproduzindo a mesma música simultaneamente (ou registrar limitação real com evidência).
2. **P1 — Player local, sessão de mídia e grupos:** organizar sessões, Media3/MediaSession, SAF e recuperação previsível.
3. **P2 — SLT Sync:** calibração acústica guiada com **12 sinais audíveis válidos por caixa**, estimador robusto (mediana + MAD), validação com grupo ativo e persistência de perfil.
4. **P3 — SLT Channel Studio:** atribuição de papéis (`L`, `R`, `C`, `Mono`, `LFE` com crossover) somente quando houver isolamento real de saída (`G2`/`G4`).
5. **P4 — SLT Motion Surround:** automação espacial contínua (`Cross-Swap`, `Pan Travel`, `Center Flow`, `Orbit`, `Manual`) preservando BPM, pitch e timeline.
6. **P5 — Expansão:** `LE_SHARED` (LE Audio/Auracast público), `WIFI_RECEIVER` (`:receiver` autenticado em LAN) e pesquisa isolada `lab/shizuku`.

## 2. Regras inegociáveis para qualquer agente ou contribuidor
- **Honestidade de capacidades:** nunca usar um único booleano para suporte. Toda capacidade transita por `UNKNOWN`, `SUPPORTED_REPORTED`, `VERIFIED`, `UNSUPPORTED`, `FAILED` ou `STALE`, sempre acompanhada de origem de evidência e timestamp.
- **Proibição de sucesso fictício:** backends que não suportam controle individual por caixa (`OEM_SHARED`, `APP_SINGLE`) devem retornar `BackendResult.Unsupported` explícito em `EndpointControl`. Jamais exibir `SLT Channel Studio` ou `SLT Motion Surround` físico como ativos sobre um fluxo puramente espelhado pelo OEM; no máximo rotular `Efeito estéreo local` quando aplicável ao player próprio.
- **Sem APIs ocultas na produção:** não usar reflexão em APIs privadas/bloqueadas no `:app` ou `:receiver`. Usar guards explícitos de `Build.VERSION.SDK_INT` (ex.: `AudioRouting.getRoutedDevice()` vs `getRoutedDevices()` em API 36+) e checagem de permissões em tempo de execução.
- **Segurança acústica e privacidade:** sinais de calibração iniciam em nível digital conservador (`-24 dBFS`), com rampas suaves, limiter abaixo de `0 dBFS` e cancelamento imediato. Captura de microfone é transitória em RAM; nunca gravar áudio permanente nem exportar MAC/serial sem redação por padrão.
- **Caminho de áudio em tempo real:** zero alocações dinâmicas descontroladas, locks bloqueantes ou logging por amostra/frame dentro do loop DSP/JNI. Atualizações de parâmetros devem ser atômicas e suavizadas por rampas.
- **Testes físicos vs. host:** testes automatizados em JVM/Rust validam matemática, protocolos, invariantes e máquinas de estado, mas **nunca substituem QA acústico em bancada**. Sem hardware conectado via ADB, resultados físicos permanecem `NOT_TESTED`.

## 3. Comandos de verificação obrigatórios
- **Rust DSP (`native/dsp`):**
  - `cargo fmt --manifest-path native/dsp/Cargo.toml --all -- --check`
  - `cargo clippy --manifest-path native/dsp/Cargo.toml --workspace --all-targets -- -D warnings`
  - `cargo test --manifest-path native/dsp/Cargo.toml --workspace`
- **Build JNI Android (`arm64-v8a` / `x86_64` com alinhamento de página de 16 KB):**
  - `powershell -ExecutionPolicy Bypass -File scripts/build-rust-android.ps1` (Windows)
  - `bash scripts/build-rust-android.sh` (Linux/CI)
- **Android / Gradle:**
  - `./gradlew lint testDebugUnitTest assembleDebug :receiver:assembleDebug`

## 4. Ambientes verificados na criação do repositório
- SO de desenvolvimento: Windows (PowerShell) + Linux Ubuntu (GitHub Actions CI)
- JDK: OpenJDK `17.0.21.1` LTS
- Gradle: `8.14.3` | Android Gradle Plugin: `8.13.2` | Kotlin: `2.2.21`
- Android SDK: `compileSdk 36`, `targetSdk 35`, `minSdk 31`, NDK `27.0.12077973`
- Rust: `rustc 1.99.0` / `cargo 1.99.0` (`aarch64-linux-android`, `x86_64-linux-android`, host)
