# ADR 0006 — Isolamento Estrito do Módulo Experimental `lab/shizuku`

- **Status:** Aceito
- **Data:** 2026-11-30

## Contexto
A especificação prevê `LAB_SHIZUKU` apenas como frente opcional e reversível de pesquisa sobre políticas de roteamento privilegiadas via ADB/shell UID, proibindo dependência de root, bootloader desbloqueado ou APIs ocultas no aplicativo de distribuição pública.

## Decisão
1. Isolar todo código e documentação de pesquisa em `:lab:shizuku`, **sem dependência** a partir de `:app` ou `:receiver` de produção.
2. Documentar claramente que `shell` UID (2000) via ADB/Shizuku **não equivale** a `system` UID (1000) e geralmente não detém `MODIFY_AUDIO_ROUTING` em ROMs de varejo assinadas.
3. Garantir que qualquer experimento em `:lab:shizuku` seja estritamente somente-leitura ou reversível, jamais alterando pareamentos ou configurações globais persistentes sem ação explícita.

## Consequências
- O APK principal (`:app`) permanece 100% limpo para distribuição direta e Google Play, enquanto o laboratório preserva trilha técnica clara para diagnósticos avançados.
