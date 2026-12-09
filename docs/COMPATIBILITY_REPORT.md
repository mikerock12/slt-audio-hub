# Relatório de Compatibilidade — SLT Audio Hub

**Dispositivo prioritário:** Xiaomi POCO X7 Pro (Android / HyperOS Global/Brasil)  
**Revisão:** 2.0 / `0.6.0-beta.1` — 2026-12-09

---

## 1. Matriz de capacidades arquiteturais vs. comprovação física

| Capacidade | Código / Host | Bancada Física (POCO X7 Pro) | Condição de Liberação na UI |
|---|---|---|---|
| Enumeração de caixas pareadas e saídas `AudioManager` | Implementado (`API 31–36+`) | `NOT_TESTED` | Permissão `BLUETOOTH_CONNECT` concedida |
| Inspeção de rotas múltiplas (`AudioRouting.getRoutedDevices()`) | Implementado (`API 36+`, fallback `getRoutedDevice()`) | `NOT_TESTED` | Guard automático de `SDK_INT` |
| Compartilhamento nativo do sistema (`OEM_SHARED`) | Implementado | `NOT_TESTED` | Liberado ao confirmar `T1` (`G1`) |
| Reprodução local SAF + Media3 + MediaSession | Implementado | `NOT_TESTED` | Disponível em `APP_SINGLE`, `OEM_SHARED` e modos avançados |
| Fan-out PCM multipista (`APP_FANOUT`) | Implementado | `NOT_TESTED` | Bloqueado até aprovação física de `T5`/`T6` (`G2`) |
| `SLT Sync` — Medição acústica de 12 sinais | Implementado (`full-duplex 2,0 s` + filtro `420–6800 Hz`) | `NOT_TESTED` | Microfone embutido `TYPE_BUILTIN_MIC` confirmado (`T8`) |
| `Teste de Som & Equalizador 3 Bandas` | Implementado (Rust `ThreeBandEq` + loop banda estéreo) | `NOT_TESTED` | Por caixa isolada em `G2`/`WIFI_RECEIVER`; comparação ao vivo + Seletor de Mídia em `OEM_SHARED` |
| `Modo 2º Plano (YouTube, Spotify, Deezer)` | Implementado (`ForegroundService mediaPlayback` + `DynamicsProcessing`) | `NOT_TESTED` | Mantém monitoramento BT ativo sem roubar foco; EQ aplicado às sessões de áudio compatíveis |
| `SLT Sync` — Aplicação individual de delay | Implementado | `NOT_TESTED` | Exige `perEndpointDelay == VERIFIED` (`G2`/`G3`); caso contrário opera em `MEASURED_ONLY` |
| `SLT Channel Studio` (`L/R/C/Mono/2.1`) | Implementado | `NOT_TESTED` | Exige `perEndpointChannel == VERIFIED` (`G2`/`G4`) |
| `SLT Motion Surround` físico entre grupos de caixas | Implementado | `NOT_TESTED` | Exige `G2`/`G4`; sem `G2`, exibe apenas `Efeito estéreo local` no player interno |
| `LE_SHARED` (LE Audio unicast / Auracast broadcast) | Implementado | `NOT_TESTED` | Requer suporte na ROM + caixas receptoras LE Audio/Auracast compatíveis (`T9`) |
| `WIFI_RECEIVER` (`:receiver` em Android secundário via LAN) | Implementado | `NOT_TESTED` | Independente de suporte Dual Audio Bluetooth; requer Wi-Fi local e pareamento autenticado |
| Captura de terceiros (`AudioPlaybackCapture`) | Implementado e exercitado no emulador Android 16 | `NOT_TESTED` | Somente com consentimento e apps que permitem captura sem DRM; distribuição aos Receivers não declara a saída original isolada |

---

## 2. Restrições documentadas da plataforma Android e HyperOS

1. **Dual Audio / Compartilhamento Bluetooth A2DP:** embora o POCO X7 Pro documente compartilhamento de áudio Bluetooth e Bluetooth 6.0, o Android público geralmente gerencia o espelhamento A2DP dentro do serviço de sistema/HAL sem expor sinks `AudioTrack` separados ao APK comum. Se `T5`/`T6` demonstrarem que dois `AudioTrack`s convergem na mesma mistura OEM, o aplicativo manterá `OEM_SHARED` ativo para tocar a mesma música em todas as caixas (`G1`) e marcará `APP_FANOUT` como `UNSUPPORTED` para aquela combinação, sugerindo `WIFI_RECEIVER` caso o usuário deseje `SLT Sync` aplicado, `Channel Studio` ou `Motion Surround` físico.
2. **LE Audio e Auracast:** caixas Bluetooth Classic (A2DP apenas) **não** se tornam receptoras Auracast por atualização do app no telefone. O transporte `LE_SHARED` só atua quando tanto o telefone quanto os receptores suportam LE Audio.
3. **Apps de streaming (Spotify, YouTube etc.):** funcionam naturalmente no modo `OEM_SHARED` porque o sistema operacional roteia o mix principal. A captura para DSP próprio (`AudioPlaybackCaptureConfiguration`) depende exclusivamente da política `allowAudioPlaybackCapture` do app de origem e de ausência de DRM.
4. **Adição versus transferência de rota:** a partir de `0.3.2-beta.1`, a saída dupla usa `RoutingController.selectRoute()` e preserva as rotas já selecionadas; `transferTo()` fica restrito a solo/calibração. A API pode ignorar rotas ausentes de `selectableRoutes`, caso em que o app abre o Compartilhar áudio nativo. A confirmação visual é `SUPPORTED_REPORTED`; somente `T1`/`T2` comprovam áudio físico simultâneo.
5. **Limitação observada na HyperOS:** mesmo com `selectRoute`, a combinação reportada pelo usuário continuou apresentando apenas uma rota selecionável. Em `0.3.3-beta.1`, o app não apresenta esse seletor como Dual Audio e consulta `BluetoothA2dp.isA2dpPlaying()` por dispositivo durante a reprodução. Se a HyperOS compartilha internamente sem expor as duas rotas ao MediaRouter2, o diagnóstico usa o estado A2DP reportado; se o Bluetooth também não reportar reprodução, o app mantém a limitação explícita em vez de anunciar sucesso.


## Relato AG-04 e SP600 no POCO X7 Pro

Nos prints, o seletor de mídia alterna a saída entre AG-04 e SP600. Em outra captura, a HyperOS mostra SP600 como **Ativo** e AG-04 como **Compartilhando áudio**. Esses estados indicam o que o sistema reportava naquele momento, sem evidência do som em ambas.

Desde a beta 0.4.0, **Caixas** usa uma única ação de grupo e preserva a rota atual. O Android pode adicionar rotas marcadas como selecionáveis. Nos demais casos, a ação abre as configurações Bluetooth para o compartilhamento nativo. O app consulta os destinos previstos para mídia em Android 13+, a sessão do MediaRouter2 e o streaming A2DP. Esses sinais são apenas reportados. Para indicar as caixas juntas, uma única fonte de evidência precisa cobrir todas as caixas consultadas. O teste acústico `T1/T2` desta beta permanece `NOT_TESTED`.


## Multicaixas Wi-Fi (0.5.0-beta.1)

- **Por que Wi-Fi:** no Android público, enviar o mesmo fluxo para vários dispositivos ao mesmo tempo (`setPreferredDevicesForStrategy`) é API de sistema, restrita a apps privilegiados ([AOSP — Combined audio device routing](https://source.android.com/docs/core/audio/combined-audio-routing)). Um app comum não consegue tocar em duas caixas A2DP clássicas simultaneamente.
- **POCO X7 Pro:** a [FAQ da Xiaomi](https://www.mi.com/global/support/faq/details/KA-529604/) confirma LC3 e Auracast. Auracast só é recebido por dispositivos LE Audio; AG-04 e SP600 aparecem com **SBC** nas configurações (Bluetooth clássico), portanto não recebem Auracast. A versão "Bluetooth 6.0" aparece apenas em fontes de terceiros ("5.4/6.0" no GSMArena).
- **Compartilhar áudio (HyperOS):** espelhamento feito pelo sistema, até duas caixas, sem controle individual. O caso relatado (AG-04 "Compartilhando áudio", SP600 "Ativo", som em só uma) é comportamento do sistema; o app não tem API para corrigi-lo.
- **O que o modo Multicaixas entrega:** N caixas, cada uma ligada por Bluetooth a um Android com SLT Receiver na mesma LAN; volume, mudo, solo, canal (Estéreo/L/R/Mono), atraso 0–1000 ms e EQ 3 bandas independentes. Testes JVM cobrem protocolo, cifra, relógio, DSP e troca real emissor↔receptor em loopback. **Reprodução física em bancada: `NOT_TESTED`.**
