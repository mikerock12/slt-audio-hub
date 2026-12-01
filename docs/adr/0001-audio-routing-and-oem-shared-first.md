# ADR 0001 — Roteamento de Áudio e Prioridade `OEM_SHARED`

- **Status:** Aceito
- **Data:** 2026-11-30

## Contexto
No Android público (sem assinatura de plataforma ou root), `AudioTrack.setPreferredDevice()` atua como dica de preferência de rota, não como garantia de roteamento simultâneo independente para múltiplos endpoints Bluetooth A2DP. Ao mesmo tempo, aparelhos como o **POCO X7 Pro (HyperOS)** documentam compartilhamento nativo de áudio Bluetooth e suporte a Bluetooth 6.0 / LC3 / Auracast.

## Decisão
1. Adotar política conservadora de seleção de backend sem trocas silenciosas:
   - **`OEM_SHARED` (prioridade para compartilhamento simples):** orienta o usuário a ativar o compartilhamento de áudio nativo do sistema quando suportado pela ROM, mantendo a rota de mídia padrão para que arquivos locais e apps de terceiros toquem simultaneamente nas caixas agrupadas pelo sistema.
   - **`APP_FANOUT`:** habilitado exclusivamente quando os testes `T5`/`T6`/`T7` comprovarem fisicamente (`VERIFIED`) que múltiplas instâncias de `AudioTrack` conseguem endereçar saídas distintas sem remixagem nem perda de isolamento.
   - **`LE_SHARED`:** integração com APIs públicas de LE Audio / Auracast quando reportadas e validadas.
   - **`WIFI_RECEIVER` / `HYBRID`:** alternativa opt-in via LAN autenticada (`:receiver`) quando o transporte Bluetooth local não expuser controle individual por caixa.
   - **`APP_SINGLE`:** fallback explícito de saída única.
2. Consultar sempre a rota efetiva via `AudioRouting.getRoutedDevice()` (API 31–35) e `AudioRouting.getRoutedDevices()` (API 36+), complementando com `AudioDeviceCallback`.
3. Backends sem isolamento real retornam `BackendResult.Unsupported` explícito em `EndpointControl`.
4. Para adicionar caixas à sessão nativa, usar `MediaRouter2.RoutingController.selectRoute()` somente com rotas presentes em `selectableRoutes`; `MediaRouter2.transferTo()` é exclusivo de transferência/solo, pois move a mídia e remove a rota anterior. Seleção é assíncrona: `REQUESTED` não equivale a `VERIFIED`, e a confirmação depende de `ControllerCallback.onControllerUpdated` e da rota reportada.
5. Complementar a inspeção com `BluetoothA2dp.isA2dpPlaying(device)` por dispositivo. Compartilhamento interno da HyperOS pode transmitir sem expor ambas as rotas no `MediaRouter2`; esse estado reportado melhora o diagnóstico, mas não equivale a confirmação acústica `VERIFIED`. O seletor de mídia de rota única não deve ser rotulado como Dual Audio.

## Consequências
- O MVP de ouvir a mesma música em duas ou mais caixas (`G1`) nunca fica bloqueado pelas restrições de `G2`–`G4`.
- O usuário recebe transparência total entre capacidade reportada pela API (`SUPPORTED_REPORTED`) e capacidade comprovada por teste (`VERIFIED`).
