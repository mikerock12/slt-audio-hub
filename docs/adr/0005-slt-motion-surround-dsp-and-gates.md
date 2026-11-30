# ADR 0005 — SLT Motion Surround: Núcleo Matemático e Gates de Backend

- **Status:** Aceito
- **Data:** 2026-11-30

## Contexto
O recurso autoral **SLT Motion Surround** move continuamente a imagem sonora entre grupos de caixas sem alterar BPM, pitch ou duração da faixa, por meio de modulação contínua de matriz de ganhos sincronizada à timeline de amostras.

## Decisão
1. Implementar no crate Rust `slt-dsp` os modos:
   - **`Cross-Swap`:** `w[n] = d * (1 - cos(2 * pi * phi[n])) / 2`, `Y_L = (1 - w) * L + w * R`, `Y_R = w * L + (1 - w) * R`, preservando `Y_L + Y_R = L + R` antes dos ganhos de grupo e derivada nula nos extremos.
   - **`Pan Travel`:** soma mono `M = 0.5 * (L + R)` com panning equal-power `gL = cos(pi * p / 2)`, `gR = sin(pi * p / 2)` e mescla `wet/dry`, garantindo movimento audível mesmo em fontes mono (`L = R`).
   - **`Center Flow` e `Orbit`:** interpolação contínua entre grupos `L -> C -> R -> C -> L` e posições azimutais discretas quando houver >= 3 destinos isolados.
   - **`Manual`:** controle direto de posição suavizado por filtro de primeira ordem por amostra (sem cliques ou saltos de fase).
2. Integrar headroom configurável (`-3 dB` a `-6 dB`) e limiter lookahead transparente abaixo de `0 dBFS`.
3. **Gate de honestidade:** o deslocamento físico entre caixas exige backend isolado (`APP_FANOUT`, `WIFI_RECEIVER` ou `HYBRID` com `G2`/`G4`). Em saída única ou `OEM_SHARED`, desabilitar promessa de movimento entre caixas físicas e rotular explicitamente `Efeito estéreo local` se aplicado apenas aos canais L/R do player local.

## Consequências
- Efeito fluido, determinístico por frame, invariante ao tamanho do bloco de buffer e transparente quanto às capacidades físicas reais.
