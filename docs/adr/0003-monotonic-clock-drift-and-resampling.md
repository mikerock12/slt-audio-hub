# ADR 0003 — Relógio Monotônico, Controle de Drift e Resampling Adaptativo

- **Status:** Aceito
- **Data:** 2026-11-30

## Contexto
Em backends com múltiplos destinos independentes (`APP_FANOUT`, `WIFI_RECEIVER`, `HYBRID`), diferenças de cristal (clock skew) e jitter de transporte causam deriva gradual entre caixas caso não exista referência temporal comum.

## Decisão
1. Adotar uma **única timeline mestre de amostras** indexada em `u64`/`i64` ancorada ao relógio monotônico (`System.nanoTime()` / `AudioTimestamp.TIMEBASE_MONOTONIC`), proibindo `System.currentTimeMillis()` para cálculos de áudio.
2. Quando `AudioTrack.getTimestamp()` ou o protocolo de rede fornecer feedback temporal válido:
   - Estimar offset e skew com filtro robusto lento (rejeitando picos instantâneos de jitter).
   - Ajustar o resampler fracionário por destino dentro de faixa estrita e auditável (`±200 ppm` padrão inicial) com suavização contínua, evitando saltos de fase ou cliques audíveis.
3. Quando o transporte não expuser feedback temporal contínuo confiável (`continuousTimingFeedback != VERIFIED`), manter compensação estática calibrada e sinalizar revalidação voluntária após reconexões ou sessões longas, sem fingir correção dinâmica.
4. Orçamento de memória fixo por destino: ring buffer limitado para suportar até `2000 ms` de atraso em `48 kHz` estéreo `f32` (~768 KiB por sink) pré-alocado fora da thread de áudio.

## Consequências
- Estabilidade previsível em execuções prolongadas (30–60 min) sem estouro de memória nem artefatos de pitch.
