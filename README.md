# SLT Audio Hub

**Kotlin · Jetpack Compose · Material 3 · Media3 · Room · Rust DSP (JNI) · Android 12+**

Central de som multicaixas para Android desenvolvida pela **Smells Like Tech**, projetada com prioridade de bancada para **POCO X7 Pro (Android / HyperOS)**. Permite reproduzir uma única fonte musical em duas ou mais caixas de som compatíveis, diagnosticar capacidades reais da ROM e do rádio Bluetooth sem suposições fictícias, calibrar o alinhamento acústico com 12 sinais de referência por caixa (**SLT Sync**), atribuir canais (**SLT Channel Studio**) e aplicar espacialização contínua (**SLT Motion Surround**) quando o transporte expuser controle isolado por destino — além de contar com receptor LAN opcional (**SLT Receiver**).

---

## Princípios de engenharia e honestidade de capacidades

Diferente de utilitários que prometem roteamento universal impossível no Android sem root, o **SLT Audio Hub** separa estritamente **capacidade declarada pela API (`SUPPORTED_REPORTED`)** de **capacidade comprovada por ensaio físico (`VERIFIED`)**:

1. **Prioridade `P0/P1` — Compartilhamento simultâneo (`OEM_SHARED` / `G1`):** reproduzir a mesma música ao mesmo tempo em múltiplas caixas Bluetooth usando o compartilhamento nativo do sistema operacional quando disponível na ROM, sem depender das funções avançadas de isolamento.
2. **Sincronização acústica guiada (`SLT Sync` / `P2`):** emissão segura de **12 estímulos audíveis janelados (`-24 dBFS`)** por caixa, captura transitória via microfone físico do aparelho (`TYPE_BUILTIN_MIC`), correlação cruzada normalizada via FFT em Rust, rejeição robusta de outliers (`MAD`) e cálculo do atraso adicional até a caixa mais lenta.
3. **Atribuição de canais (`SLT Channel Studio` / `P3`):** distribuição `L`, `R`, `C`, `Mono` e `2.1` (crossover Linkwitz-Riley) liberada exclusivamente quando o grupo comprovar destinos isolados (`G2`/`G4`).
4. **Movimento sonoro autoral (`SLT Motion Surround` / `P4`):** automação espacial contínua em tempo real (`Cross-Swap`, `Pan Travel`, `Center Flow`, `Orbit`, `Manual`) sincronizada por amostra sem alterar BPM ou pitch. Quando executado sobre saída única ou espelhada pelo OEM, é rotulado de forma transparente como **Efeito estéreo local**, nunca como deslocamento físico entre caixas.
5. **Expansão sem bloqueio (`P5`):** integração pública com **LE Audio / Auracast** (`audio/backend-le`), aplicativo complementar **SLT Receiver** (`:receiver`) para sincronismo multicaixas via Wi‑Fi LAN autenticado (`AES-256-GCM` + estimativa de clock estilo NTP + resampling adaptativo `±200 ppm`) e módulo isolado de laboratório (`lab/shizuku`, fora do APK de produção).

> **Transparência sobre garantias:** o aplicativo **não exige root**, desbloqueio de bootloader ou modificação de firmware; **não contorna DRM** nem políticas `AudioPlaybackCapture` de apps de terceiros; **não grava áudio permanente** do microfone; e **não declara Dolby Atmos, DTS ou surround discreto universal**. Os limites máximos de caixas simultâneas e a independência de canais dependem da ROM do aparelho e do firmware das caixas testadas em bancada.

---

## Multicaixas Wi-Fi (novo na 0.5.0-beta.1)

Caixas Bluetooth clássicas (SBC/A2DP) não podem receber áudio de um app comum ao mesmo tempo: o Android reserva o envio para vários dispositivos a apps de sistema. A aba **Multicaixas** resolve isso pela rede: o celular principal toca na caixa conectada a ele e envia a mesma música, sincronizada e cifrada, para outros Androids com o **SLT Receiver**, cada um ligado por Bluetooth a uma caixa. Cada caixa tem volume, mudo, solo, canal (Estéreo/L/R/Mono), atraso e EQ de 3 bandas próprios, sem limite fixo de caixas. Veja o [manual](docs/MANUAL_PT_BR.md#5-multicaixas-wi-fi-várias-caixas-com-controle-por-caixa).

---


### Caixas e Sincronia (0.5.1-beta.1)

- **Caixas**: a caixa deste celular e cada caixa Wi-Fi aparecem juntas, cada uma com volume, mudo, solo, canal, atraso, equalizador e **Testar som** próprios. O player também fica ali.
- **Sincronia**: **Sincronizar automaticamente** toca 8 estalos em cada caixa, uma por vez, mede com o microfone quando o som chega e ajusta o atraso de cada uma para todas soarem juntas. Há ajuste fino de ±1 e ±10 ms e o botão **Tocar estalos em todas** para conferir de ouvido.

### Conexão robusta e apps em segundo plano (0.6.0-beta.1)

- O Receiver abre a porta local antes de vincular o socket ao Wi-Fi e não esconde erros de rede. **Salvar e reconectar** recria o socket e reenvia o pareamento imediatamente; o Hub também tenta se recuperar quando todos os receptores estão offline.
- **Usar áudio de outros apps** captura, mediante consentimento do Android, players que permitem `AudioPlaybackCapture` e alimenta a mesma timeline cifrada de N Receivers. Cada um mantém volume, EQ, canal e atraso independentes. DRM e bloqueios do app de origem são respeitados.
- A saída original do celular principal não é anunciada como isolada ou sincronizada nesse modo; para duas caixas capturadas/sincronizadas, use dois Receivers e silencie a saída original para evitar eco.
- Hub e Receiver exibem versão/build e verificam suas atualizações no portal.

## Estrutura do repositório

```text
slt-audio-hub/
  app/                       # App Android principal (Compose M3, navegação, ForegroundService, MediaSession)
  core/model/                # Contratos de domínio, estados de capacidade, matrizes, perfis e resultados
  core/database/             # Persistência Room (12 entidades), migrações, DataStore e exportação redigida
  core/platform/             # Permissões, BluetoothInspector, AudioRouteObserver (API 31..36+), monitor térmico
  audio/engine/              # Timeline monotônica mestre, contratos PlaybackBackend/EndpointControl, JNI bridge
  audio/backend-native/      # Backends OEM_SHARED e APP_SINGLE (Media3 ExoPlayer + validação real de rota)
  audio/backend-fanout/      # Backend APP_FANOUT (N sinks, verificador T5–T8, ring buffers limitados)
  audio/backend-le/          # Backend LE_SHARED (APIs públicas Android 13+/14+ LE Audio / Broadcast)
  audio/lan-core/            # Multicaixas Wi-Fi: protocolo LAN cifrado, relógio, DSP por caixa, player agendado, NSD (minSdk 24)
  audio/backend-network/     # Contratos legados WIFI_RECEIVER / HYBRID sobre o lan-core
  feature/diagnostics/       # Diagnóstico P0, matriz experimental T0–T10, gates G0–G5 e relatórios JSON/MD
  feature/groups/            # Descoberta, assistente de compartilhamento OEM e gestão de grupos de caixas
  feature/player/            # Player local via SAF + Media3, controle de sessão e captura autorizada opt-in
  feature/calibration/       # Assistente SLT Sync (12 probes por caixa, SNR, mediana/MAD, validação de grupo)
  feature/channels/          # SLT Channel Studio (mapa 2D, presets Festa/Estéreo/3.0/2.1, teste L/R com rampa)
  feature/motion/            # SLT Motion Surround (Cross-Swap, Pan Travel, Center Flow, Orbit, Manual)
  feature/soundcheck/        # Teste de Som musical (baixo, bateria, guitarra estéreo), mute/solo e EQ 3 bandas por caixa
  receiver/                  # APK receptor opcional (:receiver) para Android/gateway secundário na LAN
  lab/shizuku/               # Módulo experimental isolado (não incluído nos APKs de produção)
  native/dsp/                # Workspace Rust (slt-dsp + slt-dsp-jni): FFT xcorr, MAD, delay Lagrange, Motion, EQ/limiter
  docs/                      # Status de implementação, ADRs 0001–0006, manual pt-BR, privacidade, licenças e QA
  scripts/                   # Scripts de cross-compilação NDK (page size 16 KB) e verificação completa
```

---

## Requisitos e compilação local

### Pré-requisitos
- **JDK 17** (testado com OpenJDK 17.0.21 LTS)
- **Android SDK** (`compileSdk 36`, `targetSdk 35`, `minSdk 31`) e **Android NDK 27+** (para compilar `libslt_dsp.so` com alinhamento de página ELF de 16 KB)
- **Rust 1.80+** (`cargo`, `rustfmt`, `clippy`) com targets `aarch64-linux-android` e `x86_64-linux-android`

### 1. Testar e validar o motor DSP em Rust (host)
```bash
cargo fmt --manifest-path native/dsp/Cargo.toml --all -- --check
cargo clippy --manifest-path native/dsp/Cargo.toml --workspace --all-targets -- -D warnings
cargo test --manifest-path native/dsp/Cargo.toml --workspace
```

### 2. Compilar bibliotecas JNI (`arm64-v8a` e `x86_64`)
No Windows (PowerShell):
```powershell
powershell -ExecutionPolicy Bypass -File scripts/build-rust-android.ps1
```
No Linux / macOS:
```bash
bash scripts/build-rust-android.sh
```

### 3. Compilar APKs, rodar Lint e testes unitários Android
```bash
./gradlew lint testDebugUnitTest assembleDebug :receiver:assembleDebug
```

Os APKs instaláveis são gerados em:
- **SLT Audio Hub (principal):** `app/build/outputs/apk/debug/app-debug.apk`
- **SLT Receiver (receptor LAN opcional):** `receiver/build/outputs/apk/debug/receiver-debug.apk`

---

## Distribuição beta e atualização

O [portal do SLT Audio Hub](https://softwares.smellsliketech.com.br/apps/slt-audio-hub/) disponibiliza o app e o receptor opcional. A aba **Sobre** verifica a versão publicada pelo `versionCode` e abre o download oficial quando há uma atualização.

Para uma nova beta, incremente o `versionCode` dos dois APKs, execute as verificações deste repositório e assine os APKs de release com a mesma identidade da versão distribuída. Nomeie os assets `SLT-Audio-Hub-<versão>-build-<versionCode>.apk` e `SLT-Audio-Hub-Receiver-<versão>-build-<versionCode>.apk`. Inclua `SHA256SUMS.txt` na release pública, então atualize a tag promovida no catálogo do portal.

---

## Documentação complementar

- [Especificação estrutural v2.0](SLT_Audio_Hub_Especificacao_Implementacao_v2.md)
- [Status de implementação e gates (`G0`–`G5`)](docs/IMPLEMENTATION_STATUS.md)
- [Relatório de compatibilidade e limites observados](docs/COMPATIBILITY_REPORT.md)
- [Roteiro de bancada para POCO X7 Pro (`T0`–`T10`)](docs/qa/BENCH_RUNBOOK_POCO_X7_PRO.md)
- [Matriz de aceitação QA (`QA-01` a `QA-11`)](docs/qa/QA_ACCEPTANCE_MATRIX.md)
- [Manual de uso em Português (pt-BR)](docs/MANUAL_PT_BR.md)
- [Política de Privacidade e Data Safety](docs/PRIVACY_AND_DATA_SAFETY.md)
- [Licenças e SBOM](docs/LICENSES_AND_SBOM.md)
- [ADRs de arquitetura (`docs/adr/`)](docs/adr/)

---

## Licença

Distribuído sob a licença **MIT**. Consulte [LICENSE](LICENSE) e [docs/LICENSES_AND_SBOM.md](docs/LICENSES_AND_SBOM.md).
