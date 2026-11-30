# Smells Like Tech Audio Hub — especificação estrutural de implementação

**Revisão:** 2.0 — 30/11/2026  
**Plataforma prioritária:** POCO X7 Pro, Android/HyperOS Global/Brasil; versão real a identificar no aparelho.  
**Produto:** SLT Audio Hub | `br.com.smellsliketech.audiohub` (proposta)  
**Entrega:** projeto Android, APK instalável, código-fonte, testes, documentação e relatório de compatibilidade.  
**Destinatário:** agente implementador (Codex/Claude Code/Gemini CLI).

> Esta revisão substitui a 1.0. A prioridade é reproduzir **a mesma música simultaneamente em duas ou mais caixas Bluetooth**, não exigir fluxos com canais distintos como condição inicial. Depois entram a sincronização acústica individual, a atribuição opcional de canais e o efeito autoral de movimento sonoro SLT Motion Surround. Não bloquear a entrega do compartilhamento básico por limitações das funções avançadas.

## 1. Visão do produto e prioridades

Transformar um celular Android em central de som multicaixas, aproveitando caixas de diferentes marcas e modelos sem exigir um conjunto proprietário. Uma única fonte musical e uma única timeline alimentam todas as saídas. A duplicação pode acontecer no sistema operacional ou em nosso motor, dependendo das capacidades reais do transporte. As caixas não estão em série elétrica: são destinos lógicos em paralelo.

### 1.1 Ordem obrigatória de entrega

| Prioridade | Recurso | Critério mínimo |
|---|---|---|
| P0 | Diagnóstico e compartilhamento nativo | Confirmar duas caixas tocando a mesma música de verdade no POCO, ou registrar limitação real |
| P1 | Player e grupos de caixas | Reproduzir, pausar, organizar e recuperar sessão em duas ou mais saídas suportadas |
| P2 | SLT Sync — calibração acústica | Selecionar cada caixa, emitir 12 sinais válidos, medir, comparar, salvar perfil e aplicar correções quando possível |
| P3 | SLT Channel Studio | Atribuir esquerda, direita, centro, mono e estéreo por caixa quando houver isolamento de sinal |
| P4 | SLT Motion Surround | Fazer a imagem sonora percorrer os grupos de caixas por crossfade suave, com controle de velocidade e intensidade |
| P5 | Expansão | Três ou mais caixas, presets, DSP avançado, LE Audio/Auracast e receptor Wi-Fi opcional |

P2–P5 são parte do plano completo, mas devem ser ativados conforme os gates de capacidade. P3/P4 nunca devem ser anunciados como funcionais em um modo que só replica o mesmo PCM para todas as caixas. Desenvolver e testar os algoritmos em host mesmo quando o hardware Bluetooth ainda não os suportar.

### 1.2 Requisitos e não garantias

- Fonte única: arquivo local, sessão de mídia nativa do Android ou captura autorizada de terceiros. Spotify/YouTube são desejados, não prometer captura ou processamento universal.
- Pelo menos duas caixas como objetivo de bancada; adicionar N dinamicamente, respeitando limites observados. Não pressupor que 3, 5 ou 8 caixas simultâneas sejam possíveis.
- Parear, listar, selecionar grupos, conectar/reconectar quando a API permitir; caso contrário conduzir o usuário às configurações do sistema. Não limpar pareamentos automaticamente.
- Sincronização medida em ms, calibração guiada de 12 estímulos por caixa, histórico, confiança, atraso adicional, ajuste fino, revalidação, persistência.
- Modo compartilhado simples funcionando independentemente dos modos avançados. Para as funções avançadas, exigir controle real e observável do destino ou funcionalidade equivalente oferecida pelo fabricante.
- Sem root, desbloqueio de bootloader, mudanças de firmware, exploração de segurança, contorno de DRM ou acesso oculto a microfone. Shizuku somente como laboratório opcional e reversível.
- Sem backend obrigatório, sem upload de áudio/microfone, sem telemetria externa por padrão. Idioma inicial pt-BR e arquitetura i18n.
- Nome Motion Surround é proposta de identidade do produto; não afirmar exclusividade mundial, patente, Dolby Atmos, DTS ou surround discreto sem verificação. O efeito é espacialização criativa de estéreo, não recuperação de canais inexistentes.

## 2. Restrições reais do Android e do POCO

A Xiaomi documenta compartilhamento de áudio simultâneo no POCO X7 Pro [R1/R2], Bluetooth 6.0 e LC3/Auracast [R3/R4]. Essas informações justificam priorizar o aparelho, mas não garantem compartilhamento A2DP multimarcas com qualquer caixa, limite N, acesso por APK nem atraso/volume independentes. A versão da ROM e as capacidades das caixas são determinantes.

O AOSP documenta roteamento combinado por APIs de sistema para apps privilegiados [R5]. `AudioTrack.setPreferredDevice()` é uma preferência, não uma garantia de rota. Consultar a rota efetiva durante reprodução por `getRoutedDevice()` e, a partir da API 36, `getRoutedDevices()`, com listener de alterações e validação física [R6/R7]. Não confundir `getMaxConnectedAudioDevices()` (limite por perfil, se disponível ao app) com número de saídas reproduzindo [R8]. Guardar nível de API, tratar retorno desconhecido, ausência de permissão, exceções e limitações de fabricante.

A2DP (Bluetooth Classic), LE Audio unicast e Auracast broadcast são transportes diferentes. Um broadcast Auracast pode atender vários receptores compatíveis com a mesma programação; não transforma uma caixa A2DP em receptor LE Audio nem implica controle arbitrário de ganho/delay por receptor. Não usar GATT/RFCOMM como se fossem entrada PCM universal. O próprio firmware pode coordenar a sincronização sem expor controles ao APK.

### 2.1 Modos de operação

| Backend | Fonte | Saídas | Delay/canal por caixa | Áudio de outros apps |
|---|---|---|---|---|
| OEM_SHARED | Sistema Android, nativa | Grupo nativo confirmado | Somente se controle específico comprovado; em geral não disponível ao APK | Sim, para mídia roteada pelo sistema, sujeito à política OEM |
| APP_SINGLE | Player SLT | Uma rota | Apenas DSP da rota única | Captura autorizada opcional |
| APP_FANOUT | Uma timeline PCM, N sinks | N AudioTracks ou backend equivalente | Sim, se cada sink for isolado e controlável de verdade | Captura autorizada opcional, sem duplicação |
| LE_SHARED | Broadcast/grupo LE compatível | Receptores LE | Condicional às APIs, capacidades e provas | Depende do sistema |
| WIFI_RECEIVER | Uma timeline PCM, N receptores SLT | Androids/gateways adicionais | Sim, controlado pelo protocolo | Captura autorizada opcional |
| HYBRID | APP_FANOUT/LE + rede | Combinação validada | Apenas sinks controláveis | Condicional |
| LAB_SHIZUKU | Política/roteamento experimental | A determinar | Não presumir | A determinar |

Seleção automática conservadora: preferir OEM_SHARED para compartilhamento simples; APP_FANOUT se teste comprovou controle de PCM por endpoint; LE_SHARED quando compatível; APP_SINGLE como fallback explícito. Wi-Fi é alternativa opcional, não exige compra para experimentar o MVP Bluetooth. Shizuku só existe em flavor de laboratório com opt-in e documentação; shell UID não equivale a system UID e não recebe todas as permissões signature. Nenhuma troca silenciosa de backend que altere o comportamento escolhido pelo usuário.

### 2.2 Modelo de capacidades, não um único booleano

Cada capacidade tem estados `UNKNOWN`, `SUPPORTED_REPORTED`, `VERIFIED`, `UNSUPPORTED`, `FAILED`, `STALE`, origem da evidência e data. A interface distingue descoberta de comprovação.

- `paired`, `connected`, `enumeratedOutput`, `activeAudibleOutput`;
- `sharedPlayback`, `maxVerifiedSharedOutputs`;
- `selectOneOutput`, `independentPcm`, `maxVerifiedIndependentOutputs`;
- `perEndpointDelay`, `perEndpointGain`, `perEndpointChannel`, `continuousTimingFeedback`;
- `leUnicast`, `broadcastSource`, `broadcastAssistant`;
- `phoneMicConcurrentWithMedia`, `stableRouteDuringCalibration`, `thirdPartyCapture`, `sourceIsolation`.

Registrar capacidades por conjunto de caixas, firmware/ROM, backend, sample rate, sessão e origem de áudio. Um resultado obtido com uma caixa isolada não certifica uma sessão com cinco caixas ativas.

## 3. P0 — diagnóstico e prova física do compartilhamento

### 3.1 APK de diagnóstico (primeira entrega)

- Obter BluetoothManager/Adapter e AudioManager; verificar recursos LE, lista de dispositivos pareados com permissão, perfis acessíveis e saídas `GET_DEVICES_OUTPUTS`. Fechar proxies e liberar listeners.
- Consultar APIs de capacidade do Bluetooth com guards de versão e permissão; não usar reflexão de API oculta no app de produção. Exportar relatório local JSON/Markdown redigindo MAC, serial e build fingerprint por padrão.
- Disponibilizar botão para abrir configurações Bluetooth e orientar o usuário a procurar compartilhamento de áudio na ROM. Não inventar intent, caminho de menu ou permissão; validar em aparelho.
- Mostrar separadamente dispositivos pareados, conectados, rota(s) relatada(s), rota(s) confirmada(s) por teste e limite efetivamente observado.
- Gerar tom/chirp seguro de teste, amostra musical local licenciada e alternância esquerda/direita para diagnóstico posterior. Não incluir música comercial de terceiros no APK.

### 3.2 Matriz de experimentos

| Teste | Procedimento | Evidência necessária |
|---|---|---|
| T0 | Uma caixa A2DP | Áudio audível, rota registrada |
| T1 | Duas caixas A2DP de modelos diferentes, compartilhamento OEM | Ambas tocam simultaneamente por >= 60 s; confirmar cada caixa isolando a escuta sem presumir pela lista de pareados |
| T2 | Mesmo teste com outro app de mídia | Ambas tocam, pausa/retomada do app de origem funcionam |
| T3 | Terceira e demais caixas, uma por vez | Contagem realmente audível e estabilidade; parar na falha, sem forçar limite |
| T4 | Desconectar/reconectar uma caixa | Estado coerente, recuperação ou fallback orientado |
| T5 | Dois AudioTracks com mesma PCM, preferências distintas | Verificar ambas as rotas reais; testar sinais A/B exclusivos para detectar remix/espelhamento |
| T6 | Sinal A apenas em A; sinal B apenas em B | Nenhuma caixa recebe o sinal lógico destinado à outra, salvo vazamento acústico medido; repetir com ambas ativas |
| T7 | Aplicar +50 ms apenas em A | Diferença medida muda aproximadamente 50 ms, B permanece estável; confirmar controle real de delay |
| T8 | Captura de microfone com playback ativo | Microfone físico do telefone confirmado, sem troca para SCO/HFP, rotas preservadas |
| T9 | LE Audio/Auracast, se receptores disponíveis | Recepção física e capacidades específicas do grupo |
| T10 | Tela apagada, Wi-Fi ativo, 30–60 min | Sem travamentos, registrar dropouts, bateria, thermal e estabilidade |

Não presumir acesso a hardware de bancada. Se o agente estiver só com emulador, gerar APK e roteiro para o proprietário executar, marcar `NOT_TESTED` nos resultados físicos, nunca inventar medição.

### 3.3 Gates independentes

- G0 — APK compila, permissões e diagnóstico funcionam.
- G1 — duas caixas reproduzem mesmo conteúdo simultaneamente; isto basta para liberar o compartilhamento básico.
- G2 — seleção/isolamento real de saída e controle por endpoint comprovados; liberar calibração avançada e DSP independente somente para esse grupo.
- G3 — correção temporal comprovada por medição simultânea após aplicação; liberar selo de sincronização validada.
- G4 — identificação de canais e Motion Surround comprovados com fixtures e caixas físicas.
- G5 — release robusto, testes, documentação, segurança e compatibilidade verificadas.

G1 não depende de G2–G4. Se G1 falhar, explicar limitação da combinação e oferecer configurações nativas, LE compatível ou receptor de rede opcional. Se G2 falhar, manter o compartilhamento nativo e, se possível, diagnóstico acústico sem alegar correção.

## 4. Arquitetura e stack

- Android nativo: Kotlin, Jetpack Compose, Material 3, Coroutines/Flow, ViewModel, Room, DataStore, AndroidX Media3/MediaSession e serviço foreground conforme target SDK.
- DSP portátil: Rust com crate puro para matriz, mistura, resampling, delay, correlação, estimador e Motion Surround; JNI enxuto, C++/Oboe opcional após profiling. Não exigir NDK para P0 se Kotlin é suficiente.
- AudioTrack/AudioRecord para provas e sinks controláveis. Oboe/AAudio não ampliam permissões nem número de rotas Bluetooth.
- Android 12/API 31 mínimo proposto; compile/target SDK estável e políticas vigentes a verificar no build. Não travar a lógica em uma versão hipotética do HyperOS.
- PCM float32 interno interleaved ou planar, 48 kHz preferencial, estéreo. Negociar formatos suportados; PCM16 no sink se necessário. Converter apenas na borda. Uma timeline e decodificação única, N buffers só nos modos controláveis.

```text
slt-audio-hub/
  app/                       # Compose, navegação, serviço de mídia
  core/model/                # IDs, estados, perfil, capacidades
  core/database/             # Room, migrações, export
  core/platform/             # permissões, Bluetooth, AudioManager
  feature/diagnostics/       # P0, matriz de provas
  feature/groups/            # dispositivos e sessões
  feature/player/            # SAF, Media3 e controle de origem
  feature/calibration/       # assistente SLT Sync
  feature/channels/          # Channel Studio
  feature/motion/            # Motion Surround e presets
  audio/engine/              # timeline, pipeline e contratos
  audio/backend-native/      # OEM_SHARED, APP_SINGLE
  audio/backend-fanout/      # N sinks, teste de isolamento
  audio/backend-le/          # integração pública autorizada
  audio/backend-network/     # futuro opcional
  native/dsp/                # workspace Rust; JNI
  receiver/                  # app receptor opcional
  lab/shizuku/               # build isolado, não produção
  docs/adr/ docs/qa/ scripts/ fixtures/
  AGENTS.md README.md
```

### 4.1 Contratos mínimos

```kotlin
interface PlaybackBackend {
    val capabilities: StateFlow<CapabilitySnapshot>
    val routes: StateFlow<List<RouteStatus>>
    suspend fun prepare(group: SpeakerGroup): BackendResult
    suspend fun start(source: SourceSpec): BackendResult
    suspend fun pause(): BackendResult
    suspend fun stop(): BackendResult
    suspend fun release()
}
interface EndpointControl {
    suspend fun setDelay(endpoint: EndpointId, delayUs: Long): BackendResult
    suspend fun setGain(endpoint: EndpointId, gainDb: Float): BackendResult
    suspend fun setMatrix(endpoint: EndpointId, matrix: ChannelMatrix): BackendResult
    suspend fun playProbe(endpoint: EndpointId, probe: ProbeSpec): BackendResult
}
```

Exemplos conceituais, não assinaturas de APIs do Android. `BackendResult` inclui `Ok`, `Unsupported`, `NeedsUserAction`, `RouteChanged`, `PermissionDenied`, `DeviceLost`, `Error`. Implementação nativa compartilhada não precisa implementar `EndpointControl`; se apresentar a interface, devolver `Unsupported` de forma explícita. Jamais devolver sucesso fictício. Não alocar/lockar/logar a cada frame no caminho de áudio em tempo real; atualização de parâmetros atômica, ring buffers limitados, métricas agregadas, backpressure.

## 5. Fonte única e pipeline de distribuição

### 5.1 Modo simples (MVP)

Em OEM_SHARED, orientar a formação do grupo pelo sistema e manter a saída padrão de mídia. O aplicativo não deve recriar a mesma música em paralelo com Spotify/YouTube: o sistema já roteia o fluxo original. Para arquivos locais usar Media3/ExoPlayer diretamente e MediaSession. Para apps de terceiros, oferecer gerenciamento de grupo e atalhos; não alegar acesso irrestrito ao transporte, controle da fila ou PCM de outro app.

### 5.2 Modo controlado avançado

```text
Arquivo local / PCM permitido
 -> decodificador único -> timeline por frame
 -> normalização de formato -> DSP global
 -> matriz de canais + Motion Surround opcional
 -> fan-out lógico (mesmas amostras no modo espelhado)
 -> [gain/EQ -> delay -> resampling adaptativo -> limiter -> sink] x N
 -> saídas efetivamente isoladas
```

O compartilhamento pode usar N filas físicas com o mesmo conteúdo para fins de atraso, sem ser N músicas/decodificações independentes. A diferença entre conteúdo e transporte deve permanecer clara no código e UI. Um único fluxo OEM duplicado internamente não permite atrasar seletivamente uma cópia a menos que haja controle nativo equivalente. Se as rotas convergirem em uma mesma saída, desabilitar DSP individual, preservar reprodução simples e explicar a limitação.

### 5.3 Captura de terceiros

- Android AudioPlaybackCaptureConfiguration + MediaProjection, consentimento explícito do sistema e `RECORD_AUDIO` quando aplicável [R11/R12]. Verificar target SDK, serviço foreground e ciclo de vida [R13].
- Apenas conteúdo que a política do app de origem, uso de áudio, perfil e DRM permitirem. Não contornar bloqueios, não capturar chamadas, não interceptar áudio protegido. A reprodução capturada pode coexistir com a original: detectar/evitar duplicação e eco; se não conseguir isolar a origem, não ativar modo DSP para aquela fonte.
- Nunca depender dessa captura para o compartilhamento nativo. Informar que Spotify/YouTube podem funcionar via áudio compartilhado do sistema mesmo quando não podem ser processados pelo motor SLT.
- Pausar/revogar captura imediatamente ao encerramento ou revogação. Não armazenar gravação ou retransmitir via internet. Calibração de microfone não é captura de playback: separar permissões, estados e objetivos.

## 6. SLT Sync — sincronização acústica por microfone

### 6.1 Experiência solicitada

Tela `Sincronia de caixas` -> selecionar grupo -> mostrar uma lista com cada caixa, status e botão `Calibrar`. O usuário coloca o POCO na posição de escuta, mantém o aparelho imóvel, reduz ruído, mantém todas as caixas em posição e seleciona a primeira. O app envia 12 sinais audíveis de referência **apenas para a caixa selecionada**, registra tempos de emissão/captura e estima o atraso em ms. Repetir caixa por caixa; ao final calcular a referência mais lenta, mostrar as compensações, validar com o grupo simultâneo e salvar `Sincronização de caixas` com nome do ambiente.

Cada teste deve indicar: caixa selecionada, `sinal 1/12` a `12/12`, forma de onda opcional, latência mais recente, mediana e confiança. Botões `Iniciar`, `Pausar/cancelar`, `Repetir`, `Próxima caixa`, `Validar grupo`, `Salvar perfil`, `Aplicar`, `Ajuste manual`.

Os 12 sinais são suficientemente audíveis para uma boa relação sinal/ruído, **não 12 estrondos no volume máximo**. Avisar antes, oferecer prévia, ganho baixo/moderado ajustável, limiter, rampas e interrupção imediata. Não aumentar volume físico ou master sem ação explícita. Não usar ultrassom como padrão, nem presumir resposta das caixas/mic fora da faixa audível.

### 6.2 Protocolo de medição

1. Pausar a música e obter consentimento do microfone. Guardar rota e volumes originais. Evitar mudanças de rota durante a calibração e não entrar em modo chamada/SCO/HFP.
2. Confirmar microfone embutido `TYPE_BUILTIN_MIC` com rota efetiva quando possível; solicitar preferência via AudioRecord; se seleção falhar ou apontar para microfone Bluetooth, sinalizar e não aprovar perfil. Preferir fonte `UNPROCESSED` quando realmente suportada, alternativa `MIC`; avaliar AGC/NS/AEC e seus efeitos. Não garantir desativação de processamento OEM.
3. Abrir captura contínua e sink de teste, pré-aquecer buffers. Medir ruído ambiente e clipping. Usar timestamps monotônicos e sample positions; não usar `System.currentTimeMillis()` nem apenas o instante da chamada `write()` como emissão física. `AudioTrack.getTimestamp()` e `AudioRecord.getTimestamp(...TIMEBASE_MONOTONIC)` quando válidos; mapear frames à mesma base de tempo. Se timestamp não refletir reprodução remota, declarar a latência como medida end-to-end relativa à timeline de injeção calibrada.
4. Gerar chirp/log sweep ou sequência pseudoaleatória conhecida, com janela suave e banda inicial aproximada de 500–6000 Hz (adaptável à caixa); duração sugerida 50–100 ms; 12 estímulos com espaçamentos variáveis de 0,8–1,5 s e guarda superior à latência/reverberação medidas. Sinal digital inicial conservador, por exemplo -24 dBFS, não limite acústico em dB SPL. Verificar volume audível com prévia.
5. Manter outros sinks silenciosos sem desconectar quando G2 permitir. Alternativa guiada: silenciar fisicamente as outras caixas sem alterar o grupo/codec; se só for possível desconectar, marcar a medição como isolada, potencialmente diferente da sessão agrupada. Se não der para distinguir fontes, não medir como caixa individual.
6. Para cada estímulo, gravar frame e timestamp de referência, correlacionar referência com captura em janela esperada (inicial até 2 s, expandir com diagnóstico), procurar chegada direta plausível antes de reflexos mais fortes, calcular SNR/confiança e verificar saturação. Guardar resultado bruto, não áudio permanente.
7. São 12 eventos de medição válidos desejados por caixa. Ruído, perda, clipping ou rota alterada invalidam evento; repetir somente inválidos até 6 extras por padrão, com botão cancelar. Se não atingir 12, relatório parcial permitido, mas não marcar calibração completa. Não fabricar dados nem substituir uma medição falha por zero.
8. Calcular mediana, MAD, percentis e jitter. Rejeitar outliers com limiar robusto (ex.: max(3 × 1,4826 × MAD, 2 ms)) e critérios de qualidade; se a exclusão reduzir abaixo de 12 válidos, coletar reposição ou marcar parcial. Se muitos eventos divergem, testar estabilidade de rota, ruído e buffer. Mostrar quantos aceitos/rejeitados.
9. Repetir por caixa em mesma posição, volume, codec, sessão e referência temporal. Guardar tempo, ambiente, backend e composição do grupo. Se mudar um desses parâmetros relevantes, revalidar. Comparações entre sessões independentes exigem referência comum estável.
10. Após calibrar todas, calcular atraso adicional por destino controlável, aplicar com transição suave, executar teste de validação com grupo ativo e salvar o estado final verdadeiro. Restaurar música e volume com consentimento; liberar microfone e track de teste.

### 6.3 Estimativa acústica e cálculo de compensação

Para cada caixa i e evento k:

```text
L[i,k] = 1000 * (t_arrival[i,k] - t_reference[i,k])  # ms
L[i]   = median(valid_events[i])
J[i]   = P95(valid_events[i]) - P05(valid_events[i])
T      = max(L[i]) + safety_margin_ms
D[i]   = T - L[i]                                 # delay adicional >= 0
N[i]   = D[i] * sample_rate / 1000                 # amostras, com fração
```

`L` inclui latência de envio, codificação/buffering, caixa, propagação acústica e contribuição da captura. Não apresentar como latência Bluetooth pura. A contribuição comum do microfone tende a cancelar na comparação relativa, desde que o caminho e o relógio sejam estáveis. A velocidade do som é ~343 m/s a 20 °C, cerca de 2,9 ms/m: a posição de escuta faz parte do perfil. Não descontar distância duas vezes.

Exemplo ilustrativo (não medições do POCO):

| Caixa | Mediana | Delay adicional | Chegada estimada |
|---|---:|---:|---:|
| JBL | 125 ms | 215 ms | 340 ms |
| Sony | 210 ms | 130 ms | 340 ms |
| Philips | 340 ms | 0 ms | 340 ms |

A margem inicial pode ser 0 ms para calibração estática; para rede/jitter, usar margem limitada e medida. Compensação não reduz o atraso absoluto: espera a caixa mais lenta. Para 48 kHz, 1 ms = 48 amostras; 0,1 ms = 4,8 amostras. Ajuste fino pode usar delay fracionário (interpolação Lagrange ou filtro apropriado) com smoothing. Resolução de interface 0,1 ms não implica exatidão física de 0,1 ms.

### 6.4 Algoritmo e contratos Rust

Implementar referência determinística em host, correlação cruzada normalizada (direta em fixtures e FFT em sinais maiores), peak detection com limiar adaptativo, interp. subamostra opcional quando SNR suficiente e quantificação de incerteza. Comparar lag de chegada com timestamp; nunca misturar domínios sem conversão. Referência AOSP de medição por correlação [R14].

```rust
pub struct ProbeResult {
    pub latency_us: i64,
    pub confidence: f32,
    pub snr_db: f32,
    pub clipped: bool,
    pub route_generation: u64,
    pub valid: bool,
}
pub struct EndpointSync {
    pub median_us: i64,
    pub jitter_us: u64,
    pub delay_us: u64,
    pub accepted: u16,
    pub rejected: u16,
}
// estimate_probe(reference, capture, time_mapping, limits) -> Result<ProbeResult, SyncError>
// robust_estimate(probes) -> Result<LatencyStats, SyncError>
// build_delay_plan(stats, margin_us, buffer_budget) -> Result<SyncPlan, SyncError>
// validate_group(before, after, uncertainty) -> ValidationReport
```

Guardar internamente microssegundos e frames de 64 bits. Limitar delay configurável inicialmente a 2000 ms por endpoint, ou menos conforme memória/latência. Não truncar valor necessário e declarar sincronizado; reportar `DelayOutOfRange`. Rejeitar NaN, overflow, valores negativos impossíveis, timestamps obsoletos e troca de rota.

### 6.5 Validação com grupo ativo

Em APP_FANOUT, usar sondas ortogonais/códigos identificáveis por caixa, com amplitude e cross-correlation controladas, ou sequência intercalada em timeline comum mantendo todos os sinks ativos. Separar chegadas no mesmo microfone, compensar diferença conhecida no agendamento, repetir. Testar antes/depois, incluir ganho conhecido, confirmar que alteração de A não altera B. A validação deve distinguir delay aplicado do residual real.

Em OEM_SHARED sem controle individual, um único estímulo pode produzir várias chegadas, mas identificar qual corresponde a qual caixa pode ser impossível por reflexos/ambiguidade. Não inferir identidades automaticamente sem evidência. Permitir medição comparativa guiada onde for possível; estado `MEASURED_ONLY`, opção de ajuste físico/nativo quando disponível. Se o sistema sincronizar por conta própria, registrar `NATIVE_SYNC_OBSERVED` com método/erro, sem afirmar que o app aplicou delay.

Metas iniciais de engenharia em sessão controlada: residual <= 5 ms para MVP avançado, <= 2 ms como meta de boa qualidade, <= 1 ms aspiracional; avaliar mediana, P95, incerteza e estabilidade de 30 min. Não prometer esses valores para toda caixa Bluetooth. Se residual ou incerteza exceder o limite do preset, marcar `NEEDS_RECALIBRATION` ou `UNVERIFIED`.

### 6.6 Drift, jitter e recalibração

Relógio mestre monotônico e timeline de amostras. Em backend controlável, ring buffer por destino, timestamps quando confiáveis, estimador robusto de offset e skew ao longo do tempo; controle lento do resampler (ppm dentro de limite testado, ex.: ±200 ppm inicial), ajuste suave de delay. Não corrigir a cada pico de jitter; não fazer saltos audíveis. Se underrun recorrente, aumentar margem dentro de orçamento ou informar falha. Se não houver observação temporal confiável, não fingir correção contínua: aplicar calibração estática e oferecer revalidação explícita.

Não deixar microfone permanentemente ativo por padrão. Recalibração rápida voluntária após reconexão, mudança de posição/volume/DSP/codec ou atualização. Correção contínua acústica só em modo experimental opt-in, com indicador de microfone e avaliação de ruído; não injetar sinais audíveis inesperadamente na música.

### 6.7 Perfil salvo

Nome do ambiente, IDs locais de caixas e backend, composição/ordem, tipo de microfone, sample rate, timestamp, firmware conhecido, volumes de calibração, 12 eventos agregados por caixa (sem gravação), medianas, jitter, confiança, correções, ajuste manual, resultado antes/depois e `routeGeneration`. Guardar separadamente `measured`, `applied` e `verified`.

Estados: `NOT_CALIBRATED`, `CALIBRATING`, `PARTIAL`, `MEASURED_ONLY`, `READY_TO_APPLY`, `APPLIED_UNVERIFIED`, `SYNC_VERIFIED`, `NATIVE_SYNC_OBSERVED`, `STALE`, `FAILED`. Um perfil salvo permanece utilizável para consulta; aplicação automática só em grupo e rota compatíveis. Atrasos individuais não podem ser transportados cegamente de uma rota isolada para uma agrupada.

## 7. SLT Channel Studio — atribuição de canais

Depois de formar o grupo e sincronizar as caixas, permitir selecionar individualmente o papel de cada caixa. O modo padrão permanece `Estéreo completo / mesma música`, sem necessidade de configurar canais. A interface mostra o plano físico em 2D com arrastar e soltar, rótulos e acessibilidade. Cada caixa pode receber L, R, C, mono, LFE (opcional e filtrado), surround L/R e traseira L/R em modos avançados. Permitir duplicar papéis para criar 2L + 2R, adicionar centro, criar grupos com quantidades diferentes e escolher pesos de ganho.

| Preset | Mapeamento | Condição |
|---|---|---|
| Festa / espelhado | Cada caixa recebe L e R completos | G1 |
| Estéreo separado | A recebe L; B recebe R | G2/G4 |
| 3.0 | A=L, B=C, C=R | G2/G4 |
| 4 caixas | 2 × L, 2 × R | G2/G4 e N confirmado |
| 5 caixas | 2 × L, C, 2 × R | G2/G4 e N confirmado |
| 2.1 | L/R + subwoofer com crossover | G2/G4 e sub compatível |
| Layout livre | Papéis e posições configuráveis | G2/G4 |
| 5.1/7.1 | Canais discretos se fonte e roteamento suportarem; upmix explicitamente identificado caso contrário | Fase futura |

Para fonte estéreo L/R normalizada, `C = 0.5*(L+R)` e `M = 0.5*(L+R)` como defaults seguros. A matriz deve permitir ganhos configuráveis com headroom. Canal mono lógico pode ser duplicado para os dois canais físicos de uma caixa estéreo, evitando saída silenciosa em um lado. Subwoofer é filtrado por low-pass com frequência configurável (80–120 Hz inicial); high-pass nas caixas principais se selecionado. Nunca mandar LFE com ganho elevado por padrão. Não usar `L-R` como surround discreto sem rotular o upmix.

Troca de atribuição em reprodução com rampas de 20–100 ms (configurável e validada), evitar clicks/pops. Botão `Identificar` por caixa emite sinal seguro isolado; botão `Testar estéreo` alterna L e R e apresenta confirmação acústica/manual. Configurações antigas preservadas se o usuário retornar ao modo festa. Ao perder um endpoint, suspender modo avançado ou retornar ao espelhado com indicação explícita e sem aumento brusco de volume.

## 8. SLT Motion Surround — movimento estéreo autoral

### 8.1 Experiência e conceito

O recurso deve fazer a imagem sonora percorrer suavemente o espaço: inicialmente L chega ao grupo esquerdo e R ao direito; em seguida os conteúdos começam a se mesclar por fade, chegam a um ponto intermediário, atravessam os lados, e retornam gradualmente à configuração original. Funciona continuamente enquanto a música toca, sem alterar pitch, BPM ou a timeline. O efeito é uma assinatura criativa opcional do SLT Audio Hub, não deve ser ativado automaticamente nem descrito como exclusividade mundial comprovada.

Com duas caixas, o movimento físico acontece entre L e R. Com quatro, distribuir entre dois grupos laterais, mantendo ganhos por caixa e normalização. Com três, usar centro opcional com nível independente e modos de passagem pelo centro. Com mais caixas e posições calibradas, oferecer órbita por azimute em uma fase posterior. Sincronização é pré-requisito recomendado e deve estar verificada para o modo físico premium; permitir teste não verificado somente com aviso claro, sem alegar sincronismo.

### 8.2 Núcleo DSP — modo Cross-Swap

Sejam `L[n]`, `R[n]` as amostras da fonte, `T` o período completo de ida e volta (em segundos), `Fs` o sample rate e `d` a profundidade entre 0 e 1. A fase deve ser contínua entre blocos; pausa preserva fase, seek segue a política escolhida. Para a oscilação suave padrão:

```text
phi[n+1] = (phi[n] + 1/(T*Fs)) mod 1
w[n] = d * (1 - cos(2*pi*phi[n])) / 2
Y_left[n]  = (1-w[n])*L[n] + w[n]*R[n]
Y_right[n] = w[n]*L[n] + (1-w[n])*R[n]
```

Com `d=1`, no começo e fim temos estéreo normal, em `T/4` e `3T/4` ambos os grupos recebem a mistura média, e em `T/2` os canais estão invertidos. A derivada é suave nos pontos de inversão. Com `d=0` a matriz é identidade. A soma dos pesos por saída é 1 e a soma dos grupos permanece L+R antes dos ganhos; a largura estéreo diminui no ponto médio e a energia acústica percebida pode variar. Para fonte mono L=R, o efeito Cross-Swap não cria movimento perceptível; explicar isso e oferecer modo Pan Travel.

| Fase do ciclo | Grupo esquerdo | Grupo direito |
|---|---|---|
| 0% | 100% L | 100% R |
| 25% | 50% L + 50% R | 50% L + 50% R |
| 50% | 100% R | 100% L |
| 75% | 50% L + 50% R | 50% L + 50% R |
| 100% | 100% L | 100% R |

Tabela considera profundidade de 100%. Não usar hard swap, inversão de fase ou alteração brusca de buffer para criar movimento. Não recalibrar delay a cada posição virtual; matriz modula ganhos, delay físico permanece constante.

### 8.3 Modos e parâmetros

- `Cross-Swap` padrão (descrito acima), `Pan Travel` (uma imagem mono se desloca L→R→L), `Center Flow` (passagem pelos grupos L/C/R), `Orbit` (som em trajetórias circulares quando houver posições/sinks suficientes), `Manual` (slider de posição). Implementar primeiro Cross-Swap e Pan Travel; outros após validação.
- Pan Travel: fonte mono `M=(L+R)/2`, posição `p` de 0 a 1, ganhos equal-power `gL=cos(pi*p/2)`, `gR=sin(pi*p/2)`, saídas `gL*M`, `gR*M`; opção de preservar estéreo original por mistura wet/dry. Equal-power não garante SPL constante em sala real; caixa próxima e interferência acústica alteram percepção.
- Center Flow: trajetória L→C→R→C→L; em cada trecho interpolar ganhos de pares adjacentes com equal-power ou linear, limitar energia e normalizar por grupo; centro pode receber conteúdo mono. Em Orbit, posições discretas de azimute, panning entre vizinhos, não chamar de áudio baseado em objetos sem uma fonte real de objetos.
- Período inicial 12 s, seleção 2–60 s; intensidade 0–100%, direção inicial (L/R), pausa do movimento, curva senoidal (default) e outras curvas contínuas; opção de manter centro fixo, largura estéreo, wet/dry, ganho master e bypass instantâneo com rampa.
- Presets propostos: `Slow Wave` (20 s, 60%), `Stereo River` (12 s, 100%), `Fast Pulse` (4 s, 70%), `Wide Drift` (35 s, 50%), `Manual`. Valores são parâmetros iniciais ajustáveis e não alegações de qualidade comprovada.
- Mostrar animação da posição/intensidade usando dados do DSP em taxa UI limitada; animação não é prova acústica. Slider e mudanças de período devem ser suavizados sem reset de fase ou salto. A automação segue frames da timeline e não timer de UI.
- Headroom inicial -3 a -6 dB conforme matriz e grupos; limiter transparente com teto abaixo de 0 dBFS e medição de redução de ganho; prevenir clipping também após EQ/crossover. Evitar bombeamento. Ganho de grupos distribuídos inicialmente proporcional a 1/sqrt(N) como opção, ajustável pela calibração de nível; coerência física e SPL não são garantidos.
- Testar conteúdos com sinais L/R distintos, L=R, L=-R, impulsos, silêncio, voz, ruído e música licenciada; o ponto médio pode cancelar conteúdo antífásico, uma consequência conhecida do crossfade. Indicar e oferecer menor profundidade, não ocultar esse comportamento.

### 8.4 Limites do efeito por backend

`APP_FANOUT` / `WIFI_RECEIVER` / outros backends isolados verificados: efeito real entre grupos físicos. `OEM_SHARED` sem isolamento: no máximo aplicar troca/mistura L/R ao estéreo do próprio player, reproduzido igualmente em todas as caixas; não existe deslocamento controlado entre caixas. Não apresentar esse modo como Motion Surround físico; rotular `Efeito estéreo local` se implementado. Não habilitar atribuição de canais por caixa nem prometer fade físico quando G2/G4 estiverem ausentes. Para fonte de terceiro não capturável, oferecer compartilhamento simples.

### 8.5 Critérios DSP e interface

- Testes de referência para w=0, 0,5, 1; profundidade zero = bypass; invariância L+R em Cross-Swap antes de outros efeitos; periodicidade sem descontinuidade; sem NaN/Inf, clipping não controlado ou troca de pitch; comportamento idêntico para tamanhos de bloco diferentes.
- Rampas de enable/disable e alterações de parâmetros; simular mudança de sample rate e seek. Teste de fonte mono demonstra que Cross-Swap não desloca; Pan Travel demonstra ganhos distintos.
- Testar sinal L/R com assinaturas diferentes, medir nos destinos físicos e confirmar transição progressiva; testar 2 e 4 caixas se disponíveis. Não basta animação ou logs de matriz.
- Desempenho: DSP por bloco menor que orçamento de renderização, sem underruns em teste de 30 min com configuração validada. Perfil de CPU/bateria/thermal e qualidade acústica registrado.

## 9. Interface, dados e experiência

Navegação principal: `Início`, `Caixas`, `Sincronia`, `Canais`, `Motion`, `Player`, `Perfis`, `Diagnóstico`, `Configurações`. Tema escuro com identidade SLT (preto/laranja, acessibilidade e tema claro opcional). Controles avançados desabilitados com explicação e botão de diagnóstico quando não suportados. Não vender capacidade sem evidência.

Fluxo de usuário principal:

1. Abrir app e conceder somente permissões necessárias.
2. Selecionar caixas e ativar compartilhamento nativo quando disponível. Testar e salvar grupo.
3. Ouvir a mesma música em todas; fonte nativa ou player local.
4. Opcional: abrir Sincronia, escolher cada caixa, medir 12 sinais, repetir para as restantes, validar e salvar perfil.
5. Opcional: escolher papéis L/R/C e layout, testar canais; selecionar Motion Surround e ajustar intensidade/período.
6. Reutilizar grupo e sincronização após reconexão; se rota mudou, solicitar validação. Botão de emergência `Parar áudio / restaurar sistema` sempre acessível.

Tela inicial mostra fonte, caixas realmente ativas, estado de grupo e sincronização, acesso rápido a modo festa e estéreo. Tela Sincronia apresenta progresso, tabela de atrasos, gráfico antes/depois, confiança e status distinguindo medido, aplicado e validado. Tela Motion apresenta mapa de caixas e ondas animadas, modos e controles, bypass. Recursos de TalkBack, labels, fontes escaláveis, alto contraste, navegação sem depender de cor e redução de animação.

### 9.1 Room e persistência

Entidades propostas: `SpeakerEntity` (ID local, nome, transporte, capacidades), `GroupEntity`, `GroupMember` (papel, posição, ordem, ganho), `CalibrationSession`, `CalibrationEndpointStats`, `ProbeMeasurement` (numérico, sem PCM), `SyncProfile`, `ChannelPreset`, `MotionPreset`, `PlaybackSession`, `CapabilityEvidence`, `DiagnosticEvent`. Foreign keys, transações, migrações e cascade explícito; export JSON versionado sem identificadores sensíveis por padrão. Não depender do nome Bluetooth como ID único; tratar IDs voláteis e reconciliação confirmada pelo usuário. DataStore para preferências, idioma, tema e onboarding.

## 10. Android: permissões, serviços e estado operacional

- `BLUETOOTH_CONNECT` e `BLUETOOTH_SCAN` no Android 12+, solicitar em contexto; `neverForLocation` apenas se o uso cumprir condições legais/técnicas documentadas [R10]. Não pedir localização precisa se desnecessária; usar permissões legadas somente em versões compatíveis.
- `RECORD_AUDIO` só para calibração/captura autorizada; não gravar em background sem fluxo legítimo e visível. `POST_NOTIFICATIONS` quando aplicável. Declarar foreground service e tipos `mediaPlayback`, `microphone`, `mediaProjection` somente quando usados, com permissões e regras do target SDK. Não misturar microfone permanente com serviço player.
- SAF para seleção de arquivos, URI grants persistentes quando apropriados; não pedir `MANAGE_EXTERNAL_STORAGE`. Android audio focus conforme SDK; lidar com interrupções, ducking/pause, chamadas, fones removidos, desconexão e alteração de rota. Não alterar volume global de forma inesperada.
- Estado `IDLE -> DISCOVERING -> GROUP_READY -> PREPARING -> PLAYING/PAUSED -> STOPPING`, eventos de `ROUTE_CHANGED`, `RECONNECTING`, `CALIBRATING`, `DEGRADED`, `ERROR`. Serializar transições com actor/mutex fora do thread DSP; usar generation token para invalidar callbacks atrasados.
- Reconnect com backoff exponencial limitado, cancelamento e ação manual. Não desligar/ligar Bluetooth automaticamente nem executar loops agressivos. Liberar AudioTrack, AudioRecord, MediaProjection, wake locks, proxies e listeners ao encerrar; restaurar ajustes efetivamente alterados pelo próprio app. Não sobrescrever uma alteração do usuário ocorrida depois.
- P0: testar `AudioTrack.setPreferredDevice()` e callbacks sem reflection. Usar AudioManager/AudioDeviceCallback e `AudioTrack` real em reprodução; distinguir preferência solicitada da saída efetiva. Não usar APIs de comunicação telefônica para roteamento de música. Para rotas OEM, orientar pelo seletor nativo quando controle não estiver exposto.

## 11. Segurança, desempenho e privacidade

APK usando APIs normais não deve danificar fisicamente o controlador Bluetooth. Riscos reais: bateria, aquecimento, coexistência Wi-Fi 2,4 GHz, perda de pacotes, travamento temporário da pilha, áudio alto e falha de rota. Não criar rotinas que estressem o rádio repetidamente. Monitorar thermal status e underrun; reduzir DSP opcional ou interromper calibração sob condição severa, informar usuário. Não usar root ou alteração de firmware como solução de produção.

- Limitar filas, memória e número de tentativas de conexão; admitir N apenas após validação. Para delay de 2 s, PCM float32 estéreo 48 kHz requer ~768 kB por destino, sem overhead; estabelecer orçamento global e evitar alocações descontroladas.
- Ganho digital, rampas, limiter, cancelamento imediato, consentimento antes dos sinais. Calibração interrompida se rota mudar para fones/auriculares não esperados, se houver clipping ou se o usuário cancelar.
- Captura de mic local e transitória; apagar buffers ao finalizar, sem envio. Diagnósticos redigidos, export somente sob ação explícita, sem MAC/serial por padrão. Não registrar tokens, caminhos sensíveis ou conteúdo de música.
- Rede opcional: pareamento autenticado, chaves por sessão, criptografia autenticada, rejeição de replay, escopo LAN, nenhuma porta exposta automaticamente à internet, consentimento dos receptores. Não usar bibliotecas sem revisão de licença e manutenção.

## 12. Expansão opcional Wi-Fi/híbrida

Caso o Bluetooth nativo não exponha controle individual, desenvolver SLT Receiver para segundo Android/gateway que receba PCM/Opus por Wi-Fi e reproduza por sua saída local, inclusive uma caixa Bluetooth conectada a ele. Não presumir Wi-Fi em uma caixa Bluetooth comum. Usar protocolo com IDs de sequência, timestamps, jitter buffer, playout deadline, sincronização de relógio por trocas de timestamp com estimativa de RTT/offset (estilo NTP), skew e resampling adaptativo. Autenticar sessão e proteger payload. Discovery somente com consentimento e dentro de LAN. Validar diferenças de latência dos enlaces locais com SLT Sync; combinar com Bluetooth apenas quando houver referência comum e rotas comprovadas. É alternativa para recursos avançados, não substituição silenciosa do requisito inicial.

## 13. Plano de testes e critérios de aceitação

### 13.1 Testes automatizados

- Unitários Kotlin: reducers de estado, guards por API, capacidades, reconexão, permissões, migrações Room, export e redaction, controle de perfil stale, fallback e falhas.
- Rust: correlação com delays conhecidos (inteiro/fracionário), ruído, multipath, clipping, outliers, estimador robusto de 12 amostras, jitter/drift, timestamps, limites e overflow; referência do delay, ganho/matriz, EQ/crossover/limiter, Motion e resampling. Fixtures determinísticos sem áudio comercial.
- Integração: source -> PCM -> N sinks virtuais -> medição de atraso esperado, simulação de rota perdida/duplicada, skew, perda de pacotes, reconexão, pausa, seek, flush e EOS. Simulação deve ser marcada como tal e jamais certificar hardware.
- UI/instrumentação: seleção e estado de caixas, calibração 1/12 até 12/12, rejeição/repetição, cancelamento, permissão negada/revogada, perfil salvo, controles desabilitados sem capacidade, navegação e acessibilidade.

### 13.2 QA físico

POCO X7 Pro com ROM/versão registradas, pelo menos duas caixas A2DP de marcas diferentes, terceira opcional, caixas LE/Auracast se disponíveis. Registrar fabricante/modelo, firmware quando possível, codecs observados, modo, fonte, sample rate, posição de escuta, quantidade de saídas audíveis, eventos e temperatura/bateria. Usar volume moderado e ambiente controlado. Testar:

| ID | Aceitação |
|---|---|
| QA-01 | Duas caixas tocam a mesma música simultaneamente por >= 60 s; teste de 30 min sem falhas recorrentes para release do modo |
| QA-02 | Spotify/YouTube ou outro app de mídia funciona no modo nativo quando OEM permite; capturas bloqueadas são respeitadas |
| QA-03 | N>2: cada saída audível confirmada, nenhuma promessa além do máximo testado |
| QA-04 | Cada caixa selecionável em modo avançado; sinais exclusivos identificados com grupo ativo |
| QA-05 | 12 sinais válidos por caixa, tempos coerentes e repetíveis; ruído/clipping rejeitados, cancelamento funciona |
| QA-06 | Compensação calculada e aplicada apenas onde suportada; residual pós-calibração medido e reduzido conforme meta e incerteza |
| QA-07 | Salvar/reabrir perfil, reconhecer alteração de rota e revalidar; não aplicar perfil stale silenciosamente |
| QA-08 | L/R/C identificáveis e isolados; layout duplicado se N suportado |
| QA-09 | Cross-Swap/Travel audível entre grupos físicos, passagem suave, sem clipping ou troca abrupta |
| QA-10 | Tela apagada, chamadas/foco, Wi-Fi, Bluetooth desligado, perda de caixa, permissão revogada, bateria baixa; recuperação segura |
| QA-11 | Sem gravação permanente, sem acessos ocultos, sem root; APK desinstala e encerra sem manter alterações indevidas |

Resultados com `PASS`, `FAIL`, `BLOCKED`, `NOT_TESTED`; incluir evidências e limitações, distinguir medidas de estimativas. Nenhum teste de emulador substitui teste de áudio acústico físico. Metas não cumpridas não impedem release do modo básico se G1 e segurança passarem; impedir anúncio dos recursos avançados não comprovados.

## 14. Backlog implementável e ordem de execução

| ID | Entrega | Critério de saída |
|---|---|---|
| AH-001 | Scaffold Android, Gradle, CI, README, AGENTS.md | Build debug, lint e unit tests |
| AH-002 | Diagnóstico Bluetooth/áudio/permissões, export | G0; capacidade reportada separada de verificada |
| AH-003 | Compartilhamento nativo e assistente OEM | Testes T0–T4, G1 ou limitação documentada |
| AH-004 | Grupos, player local, MediaSession, gerenciamento de ciclo | Mesma música em caixas verificadas; fallback seguro |
| AH-005 | Prova APP_FANOUT e isolamento | T5–T8, G2 ou bloqueio registrado |
| AH-006 | Rust DSP, timeline, ring buffer, JNI | Fixtures e benchmarking host |
| AH-007 | SLT Sync: UI, 12 probes, captura, correlação | 12 válidos, estatísticas e cancelamento |
| AH-008 | Delay, ajuste manual, validação de grupo | T7/QA-06, G3 ou measured-only |
| AH-009 | Room, sincronizações/perfis e revalidação | QA-07, migração e export |
| AH-010 | Channel Studio, matriz e presets | QA-08, G4 parcial ou modo bloqueado |
| AH-011 | Motion Cross-Swap e Pan Travel | Testes matemáticos/DSP + QA-09, G4 |
| AH-012 | Motion Center Flow, Orbit e layout ampliado | Testar grupos suportados; não bloquear MVP |
| AH-013 | Drift/jitter, resampling e ajustes adaptativos | Estabilidade mensurada, sem promessas de feedback indisponível |
| AH-014 | Expandir N, LE Audio/Auracast | Matriz de suporte física e limites reais |
| AH-015 | Captura de terceiros autorizada | Consentimento, política e isolamento verificados |
| AH-016 | Receiver Wi-Fi/híbrido opcional | Dois receptores sincronizados, segurança e opt-in |
| AH-017 | Mixer EQ/crossover/limiter, hardening, QA | Testes de DSP e segurança |
| AH-018 | Release APK/AAB, manual, relatório, CI | G5; assinatura sob controle do proprietário |
| AH-LAB | Pesquisa Shizuku/ADB, se necessária | Flavor isolado, ADR e procedimento reversível |

**MVP imediato = AH-001..004**, sem dependência de G2. Se G1 funcionar, disponibilizar a versão básica imediatamente após QA adequado. AH-005 é gate para os modos avançados; AH-006/007/010/011 podem ter implementação e testes puros em paralelo sem afirmar funcionamento físico. Se G2 falhar, oferecer diagnóstico/medição quando possível e avaliar AH-016; não insistir em APIs ocultas inseguras. Sem estimativas fictícias de prazo.

## 15. Build, publicação e licenças

- Gradle Wrapper, dependências fixadas, lock/verification metadata, versões Kotlin/AGP/SDK/NDK compatíveis, cargo lock, ABIs necessárias (`arm64-v8a` prioritária POCO). Verificar exigências vigentes de target API e page size 16 KB quando aplicável. Não alterar ambiente de desenvolvimento pessoal destrutivamente.
- CI: `./gradlew lint testDebugUnitTest assembleDebug`; `cargo fmt --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace`; instrumentação quando houver dispositivo. Ajustar comandos aos módulos existentes. Guardar artefatos e relatórios de build, não confundir build com QA físico.
- Distribuição: APK debug para bancada, APK release assinado para instalação direta, AAB para Google Play. Keystore fora do Git, assinatura sob controle do proprietário, SHA-256, versionCode crescente, changelog e política de privacidade/Data Safety. Sem upload/publicação automática sem autorização.
- Licenças: revisar Media3, RustFFT/resampler, Oboe e quaisquer bibliotecas adotadas, SBOM, atribuições, distribuição. Avaliar projetos de referência de dual audio antes de reutilizar código; não assumir licença permissiva. Evitar FFmpeg completo no MVP se decodificadores da plataforma bastarem. Não redistribuir conteúdo musical não licenciado.

## 16. Instruções ao agente implementador

1. Ler a revisão 2.0 integralmente; ela substitui a 1.0 e prioriza compartilhamento. Inspecionar repositório existente, preservar trabalho e evitar reset destrutivo. Não criar interface falsa ou simular Bluetooth em produção.
2. Criar `AGENTS.md`, `docs/IMPLEMENTATION_STATUS.md`, ADRs de roteamento, captura, relógio, calibração e Motion. Registrar versões reais de ferramentas. Validar assinaturas de APIs, nível e permissões na documentação oficial antes de usar; tratar APIs privadas como indisponíveis no flavor público.
3. Implementar AH-001..004 primeiro e entregar APK de diagnóstico/compartilhamento. Se não houver acesso ao POCO, preparar roteiro de bancada e marcar testes físicos pendentes. Não exigir independência de canais como gate do compartilhamento.
4. Implementar AH-005 e avaliar G2 com evidência; construir DSP modular e fixtures. Entregar recursos avançados em etapas, com feature flags por capacidade real e explicação de limitações. Se só existir OEM_SHARED, não aplicar delay/matrix falsamente.
5. Calibração com 12 sinais por caixa como especificado; armazenar perfil e evidência. Motion Surround deve implementar fade matemático, não apenas visual. Respeitar áudio seguro, consentimento, dados locais e recuperação.
6. Fazer commits pequenos, testes após mudanças e revisar warnings. Não instalar root, modificar firmware, limpar dispositivos, contornar DRM, publicar sem permissão ou inventar credenciais. Não mascarar exceções.
7. Reportar por etapa: código alterado, comandos reais, testes executados e resultado, APK gerado e caminho, capacidades físicas confirmadas, limitações e próximo gate. Usar `DONE`, `PARTIAL`, `BLOCKED`, `NOT_TESTED`. Nenhuma declaração de conclusão global enquanto testes aplicáveis estiverem pendentes.

### Definition of Done

- Aplicativo básico: APK instalável; diagnóstico e compartilhamento simultâneo em grupo verificado, player local, gerenciamento e fallback, segurança e relatório. Se hardware não suportar G1, entregar diagnóstico e registrar que objetivo principal não foi alcançado naquele conjunto.
- SLT Sync: protocolo real de 12 sinais, seleção individual onde viável, medição robusta, perfil persistente, delay aplicado somente com suporte e validação física. Caso não seja possível, estado measured-only/unsupported explícito.
- Channel Studio e Motion: matrizes e automação DSP testadas, comportamento físico comprovado em grupos isolados ou feature bloqueada com explicação. Não declarar surround real universal.
- Release: código reproduzível, documentação pt-BR, testes host/dispositivo, relatório, licenças e APK/AAB conforme autorização. Nenhum root obrigatório.

## 17. Referências técnicas

Fontes oficiais e referências para verificação durante implementação (consultar versão vigente). A documentação do POCO e do Android sustenta o suporte declarado e as restrições; os números de caixas e resultados acústicos dependem de bancada.

- [R1] Xiaomi — POCO X7 Pro Bluetooth audio sharing: https://www.mi.com/uk/support/faq/details/KA-528001/
- [R2] Xiaomi — POCO X7 Pro FAQ: https://www.mi.com/global/support/faq/details/KA-522489/
- [R3] Xiaomi — Bluetooth version: https://www.mi.com/global/support/faq/details/KA-529602/
- [R4] Xiaomi — Bluetooth audio protocols: https://www.mi.com/global/support/faq/details/KA-529604/
- [R5] AOSP — Combined audio device routing: https://source.android.com/docs/core/audio/combined-audio-routing
- [R6] Android — AudioTrack: https://developer.android.com/reference/android/media/AudioTrack
- [R7] Android — AudioRouting: https://developer.android.com/reference/android/media/AudioRouting
- [R8] Android — BluetoothAdapter: https://developer.android.com/reference/android/bluetooth/BluetoothAdapter
- [R9] Android — AudioRecord: https://developer.android.com/reference/android/media/AudioRecord
- [R10] Android — Bluetooth permissions: https://developer.android.com/develop/connectivity/bluetooth/bt-permissions
- [R11] Android — Audio/video capture: https://developer.android.com/media/platform/av-capture
- [R12] Android — AudioPlaybackCaptureConfiguration: https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration
- [R13] Android — Foreground service types: https://developer.android.com/about/versions/14/changes/fgs-types-required
- [R14] AOSP — Measure audio latency (correlação): https://source.android.com/docs/core/audio/latency/measure
- [R15] Android — LE Audio overview: https://developer.android.com/develop/connectivity/bluetooth/ble-audio/overview
- [R16] Bluetooth SIG — LE Audio: https://www.bluetooth.com/learn-about-bluetooth/feature-enhancements/le-audio/
- [R17] Media3: https://developer.android.com/media/media3 ; Oboe: https://github.com/google/oboe ; Shizuku (lab): https://shizuku.rikka.app/

---

**Nota final:** esta é uma especificação, não um APK compilado nem uma prova de compatibilidade física. Os parâmetros iniciais de DSP, limites, nomes de modos, metas de erro e stack são propostas revisáveis. O requisito central é ouvir a mesma música em múltiplas caixas primeiro. O SLT Sync, Channel Studio e Motion Surround elevam a experiência, mas dependem da possibilidade de identificar e controlar cada saída ou de um backend equivalente. A Xiaomi documenta compartilhamento e Auracast; a ROM e as caixas do proprietário ainda precisam de teste real.
