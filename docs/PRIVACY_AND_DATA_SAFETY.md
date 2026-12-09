# Política de Privacidade e Declaração Data Safety — SLT Audio Hub

**Aplicativo:** SLT Audio Hub (`br.com.smellsliketech.audiohub`) e SLT Receiver (`br.com.smellsliketech.audiohub.receiver`)  
**Responsável:** Smells Like Tech  
**Data de vigência:** 30/11/2026

## 1. Coleta, armazenamento e transmissão de dados
- **Consulta de atualização:** o app faz uma requisição HTTPS ao portal Softwares Smells Like Tech para ler a versão pública. A requisição não inclui versão instalada, histórico musical, dados de Bluetooth ou áudio. A comparação é local. O portal recebe a conexão e os metadados HTTP usuais.
- **Áudio e telemetria:** os arquivos de áudio, grupos, perfis e diagnóstico são tratados localmente. O SLT Receiver usa a rede LAN quando o usuário ativa o modo Wi-Fi. O app não envia telemetria, endereços MAC ou gravações ao portal.
- **Microfone (`RECORD_AUDIO`):** utilizado **exclusivamente** mediante ação explícita do usuário durante a calibração acústica **SLT Sync** (12 sinais) ou captura autorizada de áudio. As amostras de microfone permanecem apenas em buffers transitórios de memória RAM pelo tempo estrito do cálculo de correlação cruzada (~segundos) e são descartadas imediatamente ao término ou cancelamento. **Nenhuma gravação de áudio é salva em armazenamento permanente.**
- **Captura autorizada de outros apps (`MediaProjection` + `AudioPlaybackCapture`):** somente após o consentimento exibido pelo Android. O Hub processa PCM transitório em RAM e o envia cifrado apenas aos SLT Receivers escolhidos na LAN. Não captura nem armazena imagens da tela, não envia áudio à internet e não contorna bloqueios de apps ou DRM. Parar a captura ou revogar a permissão libera `AudioRecord` e `MediaProjection`.
- **Bluetooth (`BLUETOOTH_CONNECT`):** usado apenas para listar caixas de som pareadas/conectadas, inspecionar rotas de saída de áudio e auxiliar na formação de grupos. O aplicativo **não solicita localização geográfica** para varredura Bluetooth.
- **Arquivos locais (Storage Access Framework):** o player acessa apenas os arquivos de áudio selecionados explicitamente pelo usuário via seletor nativo do Android, sem solicitar `MANAGE_EXTERNAL_STORAGE`.
- **Relatórios de diagnóstico:** gerados somente quando o usuário aciona **Exportar Relatório**. Endereços MAC, números de série e `Build.FINGERPRINT` são **redigidos por padrão** (`XX:XX:XX:XX:12:34`).

## 2. Resumo para Google Play Data Safety
- **Dados compartilhados com terceiros:** Nenhum.
- **Dados coletados externamente:** Nenhum.
- **Criptografia em trânsito (modo LAN opcional):** `AES-256-GCM` com chave efêmera autenticada por sessão local.
- **Exclusão de dados:** todos os perfis de sincronização e grupos ficam apenas no banco local do aparelho e são integralmente removidos ao limpar os dados ou desinstalar o aplicativo.
