# ADR 0002 — Captura Autorizada de Áudio de Terceiros e Limites de DRM

- **Status:** Aceito
- **Data:** 2026-11-30

## Contexto
Usuários desejam ouvir fontes como players externos enquanto utilizam múltiplos alto-falantes. No Android 10+, `AudioPlaybackCaptureConfiguration` combinada a `MediaProjection` permite capturar áudio apenas de aplicativos que autorizam captura (`ALLOW_CAPTURE_BY_ALL`), excluindo chamadas de voz e fluxos protegidos por DRM.

## Decisão
1. **Independência no modo nativo:** em `OEM_SHARED`, o SLT Audio Hub **não captura** nem reprocessa o áudio de apps externos; o próprio Android/OEM distribui o fluxo original sem latência extra nem bloqueios de política.
2. **Captura opt-in apenas para modos DSP controlados:** quando o usuário solicitar processamento pelo motor SLT (`APP_FANOUT` ou `WIFI_RECEIVER`), exigir consentimento explícito do sistema (`MediaProjection` + `RECORD_AUDIO`) em serviço foreground com tipo `mediaProjection` declarado conforme Android 14+.
3. **Prevenção de eco/duplicação:** verificar isolamento entre o fluxo original e os sinks de saída. Se a captura coexistir audivelmente na mesma saída sem isolamento (`sourceIsolation != VERIFIED`), abortar a ativação do DSP para aquela fonte e orientar o uso de `OEM_SHARED` ou player local.
4. **Privacidade e conformidade:** jamais contornar DRM ou bloqueios `ALLOW_CAPTURE_BY_NONE`, jamais persistir PCM capturado em disco, e encerrar imediatamente a projeção ao pausar/parar ou perder foco/permissão.

## Consequências
- Total conformidade com políticas de segurança do Android e Google Play.
- Ausência de promessas irreais sobre captura universal de serviços de streaming.
