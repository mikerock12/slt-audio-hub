# Roteiro de Bancada Física — POCO X7 Pro (`T0` a `T10`)

Este documento orienta a execução presencial dos testes físicos no **POCO X7 Pro** com caixas Bluetooth reais, conforme seção 3.2 da especificação v2.0.

## Preparação do ambiente
1. Instale `app-debug.apk` no POCO X7 Pro:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
2. Anote na aba **Diagnóstico** do app: versão exata do Android, versão do HyperOS, patch de segurança, modelos das caixas Bluetooth e codecs ativos nas Opções do Desenvolvedor / Bluetooth.
3. Ajuste o volume em nível moderado e posicione as caixas a pelo menos 1,5 m entre si, com o POCO X7 Pro na posição central de escuta.

## Procedimento passo a passo

| Teste | Como executar no app | Critério para marcar `PASS` |
|---|---|---|
| **T0** | Conecte 1 caixa A2DP -> aba *Diagnóstico* -> `Tocar Tom Seguro (T0)` | Áudio limpo na caixa e rota `TYPE_BLUETOOTH_A2DP` confirmada em tela. |
| **T1** | Conecte 2 caixas A2DP de marcas diferentes -> ative compartilhamento de áudio Bluetooth na HyperOS -> toque amostra local por >= 60 s | Ambas as caixas emitem o mesmo som simultaneamente (isole o ouvido próximo a cada uma). Libera **Gate G1**. |
| **T2** | Com o grupo nativo ativo, abra outro player de mídia (ex.: Spotify/YouTube) e teste play/pause | Ambas as caixas reproduzem e pausam normalmente pelo sistema. |
| **T3** | Se possuir 3ª ou 4ª caixa, conecte uma por vez e verifique quantas realmente permanecem audíveis | Registre o limite máximo real observado (`maxVerifiedSharedOutputs`) sem forçar reconexões em loop. |
| **T4** | Desligue uma das caixas durante a reprodução e religue-a após 10 s | O app detecta `ROUTE_CHANGED`, evita estouro de volume e orienta/retoma estado coerente. |
| **T5** | Na aba *Diagnóstico -> Provas Avançadas*, execute `Prova T5 (Dois AudioTracks)` | Verifique se o Android/HyperOS mantém 2 rotas independentes ou se espelha/mistura ambas. |
| **T6** | Execute `Prova T6 (Isolamento A/B)`: tom grave apenas em A e tom agudo apenas em B, depois simultâneos | Nenhuma caixa reproduz o tom lógico destinado à outra. Comprova isolamento real (**Gate G2**). |
| **T7** | Se `T6` passou, execute `Prova T7 (+50 ms em A)` e meça no *SLT Sync* antes/depois | A diferença relativa entre A e B desloca ~50 ms (± incerteza acústica), mantendo B estável. |
| **T8** | Execute `Prova T8 (Microfone simultâneo)` | O app confirma `TYPE_BUILTIN_MIC` sem derrubar A2DP para modo chamada mono (`SCO`/`HFP`). |
| **T9** | Se possuir receptores LE Audio / Auracast compatíveis, teste conexão em `LE_SHARED` | Recepção física confirmada e capacidades específicas registradas. |
| **T10** | Deixe tocando com tela apagada e Wi‑Fi 2,4/5 GHz ativo por 30–60 min | Sem crash/ANR; exportar relatório JSON/Markdown com contagem de underruns, bateria e status térmico. |
| **T11 (0.3.3)** | Conecte 2 caixas A2DP (`AG-04` + `SP600`) -> ative *Compartilhar áudio* na primeira caixa nas Configurações Bluetooth e confirme a segunda quando solicitado -> inicie música -> aba *Caixas* -> *Atualizar* e verifique `isA2dpPlaying` por caixa -> salve grupo -> ative *Modo 2º Plano* e abra Spotify/YouTube/Deezer. Não use o seletor de troca de rota para formar o grupo. | Ambas emitem som (T1/T2) e o app reporta reprodução A2DP em ambas mesmo se o MediaRouter2 expuser apenas uma rota; o serviço permanece ativo em 2º plano sem pausar players externos. Se a ROM não oferecer multisseleção nem reprodução A2DP na segunda caixa, registrar `BLOCKED`, não `PASS`. |

Ao finalizar, toque em **Exportar Relatório de Diagnóstico (Redigido)** e anexe o arquivo gerado em `docs/qa/` para atualizar os gates físicos de `NOT_TESTED` para `PASS` ou `BLOCKED` com evidência real.
