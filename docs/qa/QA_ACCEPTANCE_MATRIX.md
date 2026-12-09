# Matriz de Aceitação de QA (`QA-01` a `QA-12`)

Status consolidado na entrega de código inicial (sem hardware conectado via ADB no ambiente de build; testes de host `PASS`, testes acústicos físicos `NOT_TESTED` aguardando bancada com o POCO X7 Pro):

| ID | Critério de Aceitação | Validação Automatizada (Host) | Bancada Física (POCO X7 Pro) | Evidência / Referência |
|---|---|---|---|---|
| **QA-01** | Duas caixas tocam a mesma música simultaneamente por >= 60 s e 30 min sem falhas | `PASS` (máquina de sessão e monitor de rotas) | `NOT_TESTED` | Roteiro `T1`/`T10` em `BENCH_RUNBOOK_POCO_X7_PRO.md` |
| **QA-02** | App externo funciona em `OEM_SHARED`; capturas bloqueadas/DRM respeitadas | `PASS` (guards `ThirdPartyCaptureController`) | `NOT_TESTED` | ADR 0002 + Roteiro `T2` |
| **QA-03** | `N > 2`: apenas saídas audíveis confirmadas são anunciadas | `PASS` (`CapabilitySnapshotTest`) | `NOT_TESTED` | Roteiro `T3` |
| **QA-04** | Seleção individual e sinais exclusivos identificados com grupo ativo | `PASS` (`FanoutIsolationVerifierTest`) | `NOT_TESTED` | Roteiro `T5`/`T6` |
| **QA-05** | 12 sinais válidos por caixa, outliers/clipping rejeitados, cancelamento imediato | `PASS` (`sync::tests` em Rust + `CalibrationCoordinatorTest`) | `NOT_TESTED` | ADR 0004 |
| **QA-06** | Compensação aplicada onde suportada; residual pós-calibração medido | `PASS` (erro < 0,1 ms em fixtures sintéticas 48 kHz) | `NOT_TESTED` | Roteiro `T7` + validação de grupo |
| **QA-07** | Salvar/reabrir perfil, detectar alteração de rota (`STALE`) e não aplicar cegamente | `PASS` (`SyncProfilePolicyTest`) | `NOT_TESTED` | Entidades Room `SyncProfile` + `routeGeneration` |
| **QA-08** | `L/R/C` identificáveis e isolados em grupos `G2`/`G4` | `PASS` (`matrix::tests` em Rust + `ChannelStudioViewModelTest`) | `NOT_TESTED` | `SLT Channel Studio` |
| **QA-09** | `Cross-Swap` e `Pan Travel` suaves, invariantes e sem clipping | `PASS` (`motion::tests` em Rust) | `NOT_TESTED` | ADR 0005 |
| **QA-10** | Tela apagada, foco de áudio, desconexão, permissão revogada, térmico | `PASS` (`OperationalStateMachineTest`) | `NOT_TESTED` | Roteiro `T4`/`T10` |
| **QA-11** | Sem gravação permanente, sem APIs ocultas/root, redação de MAC por padrão | `PASS` (`RedactionExporterTest` + Android Lint) | `NOT_TESTED` | `PRIVACY_AND_DATA_SAFETY.md` |
| **QA-12** | Reconexão real do Receiver, relógio e ajustes individuais; captura autorizada continua em segundo plano e encerra corretamente | `PASS` (JVM + instrumentação Android 16 e fluxo de consentimento no AVD) | `NOT_TESTED` | `LanAndroidLoopbackTest`, `MultiSpeakerCaptureTimelineTest`; prova acústica multiaparelho pendente |
