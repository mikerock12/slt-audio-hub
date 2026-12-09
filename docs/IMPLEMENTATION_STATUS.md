# Status de Implementação — SLT Audio Hub

**Revisão:** 2.0 / Release `0.6.0-beta.1` (baseada em `SLT_Audio_Hub_Especificacao_Implementacao_v2.md`)
**Última atualização:** 2026-12-09
**Dispositivo via ADB durante build:** emulador Android 16/API 36. O teste instrumentado Hub↔Receiver com sockets Android reais passou; os dois celulares físicos e as caixas Bluetooth permanecem `NOT_TESTED` em bancada acústica.

---

## 1. Status do Backlog (`AH-001` .. `AH-018` + `AH-LAB`)

| ID | Entrega | Código & Testes Host | Validação Acústica Física | Observações |
|---|---|---|---|---|
| `AH-001` | Scaffold Android multimódulo, Gradle 8.14.3, CI GitHub Actions, README, AGENTS.md | `DONE` | N/A | Build reproduzível com JDK 17, AGP 8.13.2, Kotlin 2.2.21, `compileSdk 36`. |
| `AH-002` | Diagnóstico Bluetooth/áudio/permissões e exportação redigida JSON/MD | `DONE` | `NOT_TESTED` | Separa estritamente `SUPPORTED_REPORTED` de `VERIFIED`; redige MAC/serial por padrão. |
| `AH-003` | Compartilhamento nativo `OEM_SHARED` e assistente de configuração OEM | `DONE` | `NOT_TESTED` | Assistente abre configurações Bluetooth da ROM e registra resultados `T0`–`T4`. |
| `AH-004` | Grupos de caixas, player local SAF/Media3, MediaSession, ForegroundService | `DONE` | `NOT_TESTED` | Máquina operacional `IDLE -> DISCOVERING -> GROUP_READY -> PREPARING -> PLAYING/PAUSED -> STOPPING` com `generationToken`. |
| `AH-005` | Backend `APP_FANOUT` e verificador de isolamento `T5`–`T8` | `DONE` | `NOT_TESTED` | Sinais exclusivos A/B e teste de +50 ms; bloqueia DSP por endpoint até `G2` ser `VERIFIED`. |
| `AH-006` | Workspace Rust `slt-dsp` + `slt-dsp-jni`, timeline, ring buffer, alinhamento ELF 16 KB | `DONE` | N/A | Compilado para host + `arm64-v8a` + `x86_64` com `-Wl,-z,max-page-size=16384`. |
| `AH-007` | Assistente `SLT Sync`: 12 sinais audíveis por caixa, captura `TYPE_BUILTIN_MIC`, xcorr FFT | `DONE` | `NOT_TESTED` | Chirp logarítmico `-24 dBFS` (500–6000 Hz, Hann), mediana + MAD, até 6 repetições de inválidos. |
| `AH-008` | Aplicação de atraso fracionário Lagrange, ajuste fino (0,1 ms) e validação de grupo | `DONE` | `NOT_TESTED` | Estado `MEASURED_ONLY` automático quando o backend é `OEM_SHARED` sem controle individual. |
| `AH-009` | Persistência Room completa (12 entidades), migração, DataStore e detecção de perfil `STALE` | `DONE` | `NOT_TESTED` | Separa `measured`, `applied` e `verified`; invalida aplicação automática se rota mudar. |
| `AH-010` | `SLT Channel Studio`: mapa 2D, matrizes e presets (`Festa`, `Estéreo`, `3.0`, `4/5 caixas`, `2.1`) | `DONE` | `NOT_TESTED` | Rampas de 20–100 ms livres de cliques; desabilitado com explicação caso `G2` não esteja verificado. |
| `AH-011` | `SLT Motion Surround`: `Cross-Swap` e `Pan Travel` | `DONE` | `NOT_TESTED` | Invariantes matemáticas verificadas em testes Rust; alerta explícito para fonte mono em Cross-Swap. |
| `AH-012` | `SLT Motion Surround`: `Center Flow`, `Orbit` e `Manual` | `DONE` | `NOT_TESTED` | Suavização contínua por amostra sem reset de fase; badge honesto `Efeito estéreo local` vs físico. |
| `AH-013` | Estimador de drift/skew e resampler adaptativo (`±200 ppm`) | `DONE` | `NOT_TESTED` | Opera apenas quando `continuousTimingFeedback` é confiável; caso contrário mantém delay estático. |
| `AH-014` | Expansão `LE_SHARED` (APIs públicas LE Audio / Auracast Android 13+/14+) | `DONE` | `NOT_TESTED` | Sem reflexão oculta; consulta `BluetoothAdapter.isLeAudioSupported()` e broadcast assistant público. |
| `AH-015` | Captura autorizada de terceiros (`MediaProjection` + `AudioPlaybackCaptureConfiguration`) | `DONE` | `NOT_TESTED` | Opt-in explícito, proteção contra eco/duplicação e respeito total a políticas DRM. |
| `AH-016` | `WIFI_RECEIVER` + APK `:receiver` (LAN autenticada AES-256-GCM + clock sync NTP-like) | `DONE` | `NOT_TESTED` | Alternativa real para controle individual multicaixas usando Androids/gateways secundários na LAN. |
| `AH-017` | Mixer biquad (EQ/crossover Linkwitz-Riley), limiter lookahead, monitor térmico e hardening | `DONE` | `NOT_TESTED` | Redução preventiva de DSP opcional sob estresse térmico severo (`THERMAL_STATUS_SEVERE`). |
| `AH-018` | Build de APKs, manual pt-BR, relatório de compatibilidade, licenças/SBOM e CI | `DONE` | `NOT_TESTED` | Assinatura de produção mantida fora do Git sob controle exclusivo do proprietário. |
| `AH-019` | Descoberta multi-Bluetooth (`BluetoothProfile.A2DP`/`LE_AUDIO` + Seletor de Saída), `SLT Sync` full-duplex 2 s + passa-faixa `420–6800 Hz`, Serviço em 2º plano (`DynamicsProcessing` para apps externos) e **Teste de Som + EQ 3 bandas** (`:feature:soundcheck`, Room v3) | `DONE` | `NOT_TESTED` | Release `0.3.0-beta.1` (`versionCode = 2`). |
| `AH-020` | Saída dupla por adição de rotas (`selectRoute`, sem `transferTo`), confirmação assíncrona e fallback guiado HyperOS | `DONE` | `NOT_TESTED` | Release `0.3.2-beta.1` (`versionCode = 4`). Corrige a alternância AG-04/SP600 observada em `0.3.1`; `T1`/`T2` ainda exigem bancada. |
| `AH-021` | Diagnóstico A2DP por caixa via `isA2dpPlaying` e fluxo HyperOS sem rotular troca de rota como Dual Audio | `DONE` | `NOT_TESTED` | Release `0.3.3-beta.1` (`versionCode = 5`). Em `0.3.2`, a HyperOS continuou expondo apenas uma rota selecionável; o app não declara ativação automática quando a ROM não oferece `selectableRoutes`. |
| `AH-022` | **Multicaixas Wi-Fi funcional**: módulo `:audio:lan-core` (protocolo v3 com nonce por sentido, relógio por menor RTT, `EndpointDsp` com EQ 3 bandas/canal/volume em rampa, `ScheduledPcmPlayer` com correção de deriva por `AudioTimestamp`, decodificação `MediaCodec`, descoberta NSD), aba **Multicaixas** com controle independente por caixa e SLT Receiver reescrito (serviço em primeiro plano, Android 8+) | `DONE` (11 testes JVM, incluindo emissor↔receptor em loopback) | `NOT_TESTED` | Release `0.5.0-beta.1` (`versionCode = 7`). Substitui o `WifiReceiverBackend` antigo, que não enviava áudio. Sincronia acústica entre caixas Bluetooth depende do atraso de cada rádio e é ajustável por caixa. |
| `AH-023` | **Caixas Wi-Fi nas abas Caixas e Sincronia**: a aba Caixas lista este celular e cada caixa Wi-Fi (SLT Receiver) com player, volume, mudo, solo, canal, atraso, EQ e botão "Testar som" por caixa; a aba Sincronia mede cada caixa pelo microfone (8 estalos de 30 ms, correlação cruzada normalizada, mediana com descarte de ecos) e aplica o atraso que alinha todas com a mais lenta, com ajuste fino ±1/±10 ms | `DONE` (4 testes JVM de detecção com ruído e eco e de alinhamento) | `NOT_TESTED` | Release `0.5.1-beta.1` (`versionCode = 8`). O receptor também passou a mostrar "Conectado" assim que recebe qualquer pacote do Hub. |
| `AH-024` | **Receptor Wi-Fi conecta mesmo com dados móveis ativos**: Hub e SLT Receiver prendem o socket UDP à rede Wi-Fi/cabo (`Network.bindSocket`) e refazem a ligação quando o Wi-Fi muda, porque o HyperOS e o Samsung podem usar os dados móveis como rede padrão e aí o tráfego da casa não chega. O Hub mostra o próprio endereço, erros de envio e um cartão para corrigir nome, endereço e código do receptor; o Receiver avisa quando o Hub usa outro código | `DONE` (16 testes JVM, incluindo troca de socket em loopback) | `NOT_TESTED` | Release `0.5.2-beta.1` (`versionCode = 9`). |
| `AH-025` | **Reconexão robusta do Receiver + captura autorizada de outros apps**: Receiver abre a porta antes de `Network.bindSocket`, erros deixam de ser engolidos, Hub recria o socket ao salvar/reconectar e faz retry quando todos os receptores estão offline. Nova captura `MediaProjection` + `AudioPlaybackCapture` alimenta a mesma timeline PCM e os mesmos controles independentes de N Receivers, com serviço `mediaProjection` e encerramento/revogação. Hub e Receiver têm Sobre/atualização | `DONE` (testes JVM + 1 teste instrumentado Android 16: configuração, EQ/canal/delay, relógio e reconexão; captura e segundo plano exercitados no AVD) | `NOT_TESTED` | Release `0.6.0-beta.1` (`versionCode = 10`). Apps podem bloquear captura/DRM; a saída original do aparelho principal não é declarada isolada nem sincronizada. |
| `AH-LAB` | Módulo experimental isolado `:lab:shizuku` e ADR 0006 | `DONE` | `NOT_TESTED` | Totalmente desacoplado de `:app` e `:receiver`. |

---

## 2. Estado atual dos Gates (`G0`–`G5`)

- **`G0` (Build, permissões, diagnóstico e testes em host):** `DONE` — Compilação limpa, Lint e suítes unitárias Kotlin + Rust aprovadas.
- **`G1` ( Compartilhamento simultâneo físico em >= 2 caixas no POCO X7 Pro):** `NOT_TESTED` — Aguardando execução do roteiro `T0`–`T4` no aparelho físico ([BENCH_RUNBOOK_POCO_X7_PRO.md](qa/BENCH_RUNBOOK_POCO_X7_PRO.md)).
- **`G2` (Seleção/isolamento físico por endpoint em `APP_FANOUT` ou `WIFI_RECEIVER`):** `NOT_TESTED` — Aguardando execução de `T5`–`T8`.
- **`G3` (Redução comprovada do erro temporal residual pós-calibração com grupo ativo):** `NOT_TESTED` — Matemática validada em fixtures com precisão subamostra; aguarda bancada acústica.
- **`G4` (Isolamento físico de canais e `SLT Motion Surround` entre caixas físicas):** `NOT_TESTED` — Matrizes e automação DSP validadas em host; aguarda bancada com `G2` ativo.
- **`G5` (Engenharia de release, CI, documentação, privacidade e empacotamento):** `DONE` em nível de código/CI; aguarda assinatura de chave privada do proprietário e fechamento da planilha física `QA-01..QA-11` para certificação de hardware.
