# ADR 0004 — Protocolo SLT Sync de 12 Sinais Acústicos e Estimador Robusto

- **Status:** Aceito
- **Data:** 2026-11-30

## Contexto
Caixas Bluetooth de marcas e codecs distintos apresentam latências acústicas end-to-end muito diferentes (tipicamente 80 ms a 400+ ms), somadas ao tempo de propagação no ar (~2,9 ms/m a 20 °C). Uma única medição impulsiva é vulnerável a ruído ambiente, reflexões de sala e jitter de pacotes.

## Decisão
1. **Microfone físico confirmado:** validar `AudioDeviceInfo.TYPE_BUILTIN_MIC` (preferindo fonte `UNPROCESSED` quando suportada, fallback `MIC`) sem entrar em modo telefonia (`MODE_IN_COMMUNICATION` / SCO / HFP). Se a rota de entrada cair em microfone Bluetooth, rejeitar a calibração.
2. **Estímulo seguro:** chirp logarítmico janelado (Hann) na banda `500 Hz – 6000 Hz`, duração `80 ms`, amplitude digital inicial conservadora `-24 dBFS` com limiter ativo, prévia opcional e espaçamento pseudoaleatório entre `800 ms` e `1500 ms`.
3. **Meta de 12 eventos válidos por caixa:** eventos com clipping, SNR insuficiente, baixa confiança de pico ou alteração de `routeGeneration` são marcados inválidos e repetidos até o teto de 6 tentativas extras. Menos de 12 válidos gera estado `PARTIAL`, nunca `READY_TO_APPLY` completo.
4. **Estatística robusta em Rust (`slt-dsp`):**
   - Correlação cruzada normalizada via FFT (e direta para janelas curtas) com detecção do primeiro pico direto plausível antes de reflexões tardias e interpolação parabólica subamostra quando SNR permite.
   - Rejeição de outliers via `max(3 * 1.4826 * MAD, 2000 us)`.
   - Cálculo de mediana `L[i]`, jitter `P95 - P05`, alvo `T = max(L[i]) + margin` e atraso adicional `D[i] = T - L[i]` limitado a `2000 ms` (`DelayOutOfRange` explícito acima disso).
5. **Separação rigorosa de estados:** `measured`, `applied` e `verified` são persistidos separadamente no Room (`SyncProfile`).

## Consequências
- Medições reproduzíveis, auditáveis e seguras para os alto-falantes e ouvidos do usuário, sem gravar áudio permanente.
