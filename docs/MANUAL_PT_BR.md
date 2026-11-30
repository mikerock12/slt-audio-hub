# Manual de Uso — SLT Audio Hub (pt-BR)

## 1. Primeiros passos e compartilhamento simples (Modo Festa)
1. Ligue suas caixas Bluetooth e pareie-as normalmente nas configurações do seu **POCO X7 Pro** (ou outro Android 12+).
2. Abra o **SLT Audio Hub** e conceda a permissão de **Dispositivos próximos (`BLUETOOTH_CONNECT`)** quando solicitado.
3. Acesse a aba **Diagnóstico** para verificar quais caixas aparecem conectadas e clique em **Abrir Configurações Bluetooth OEM** para ativar o recurso nativo de **Compartilhamento de Áudio / Dual Audio** da HyperOS, se disponível.
4. Na aba **Caixas**, crie um grupo com as caixas ativas, execute o **Teste Rápido de Grupo** e confirme que ambas emitem som simultaneamente.
5. Na aba **Player**, abra um arquivo de música local (MP3/FLAC/WAV/OGG via seletor seguro do Android) ou reproduza no seu app preferido usando o compartilhamento nativo do sistema.

> **Botão de Emergência:** em qualquer tela, o botão superior **Parar Áudio / Restaurar** interrompe imediatamente reprodução, sinais de teste e capturas, devolvendo o estado seguro.

## 2. Sincronização acústica guiada (SLT Sync — 12 sinais)
1. Posicione as caixas no ambiente e coloque o celular na **posição principal de escuta**. Mantenha o ambiente silencioso e o aparelho imóvel.
2. Abra a aba **Sincronia**, selecione o grupo e toque em **Calibrar** na primeira caixa:
   - O aplicativo verifica se o **microfone embutido do telefone** está ativo (nunca o microfone da caixa Bluetooth).
   - Use **Prévia de Volume** para confirmar que o sinal suave (`-24 dBFS`) é audível sem incomodar.
   - Durante o teste, o app emite **12 sinais curtos** (`1/12` até `12/12`), mede a chegada direta, descarta picos com ruído/clipping e calcula a **mediana** e a **confiança**.
3. Repita para cada caixa do grupo. Ao concluir:
   - Se o grupo estiver em um modo com controle individual comprovado (`APP_FANOUT` ou `WIFI_RECEIVER`), toque em **Aplicar e Validar Grupo** para atrasar digitalmente as caixas mais rápidas até alinharem com a mais lenta, e salve o perfil com o nome do ambiente (ex.: *Sala de Estar*).
   - Se o grupo estiver em `OEM_SHARED` (onde o sistema duplica o mesmo sinal sem controle individual por APK), o perfil é salvo honestamente como **Somente Medido (`MEASURED_ONLY`)**, exibindo a diferença em milissegundos e a distância equivalente (~34,3 cm por ms) para auxiliar no posicionamento físico.

## 3. SLT Channel Studio (Atribuição de Canais)
Disponível quando o grupo possui isolamento físico verificado (`G2`):
- Escolha entre **Festa / Espelhado**, **Estéreo Separado (L / R)**, **3.0 (L / C / R)**, **4 ou 5 caixas**, **2.1 com Crossover** (80–120 Hz) ou **Layout Livre** no mapa 2D.
- Use **Identificar** para tocar um sinal suave apenas em uma caixa específica e **Testar Estéreo** para validar esquerda e direita com transição suave.

## 4. SLT Motion Surround
- **Cross-Swap:** faz os canais Esquerdo e Direito trocarem de lado progressivamente por crossfade cosseno contínuo, passando pelo centro e retornando sem alterar o ritmo da música. *(Nota: em gravações puramente mono `L=R`, use o modo **Pan Travel** para perceber o deslocamento espacial).*
- **Pan Travel, Center Flow, Orbit e Manual:** ajuste período (`2 s` a `60 s`), intensidade (`0%` a `100%`) ou escolha presets como *Slow Wave*, *Stereo River*, *Fast Pulse* e *Wide Drift*.
- Caso o grupo não possua saídas isoladas (`G2`), o painel informa claramente que o efeito operará apenas como **Efeito estéreo local** no player interno.

## 5. Expansão com SLT Receiver (Wi-Fi LAN opcional)
Quando uma combinação de caixas Bluetooth não permitir controle individual de atraso/canais no mesmo celular, instale o APK complementar **SLT Receiver** em um segundo aparelho Android conectado a uma das caixas na mesma rede Wi‑Fi local, pareie com código autenticado de sessão e utilize o modo `WIFI_RECEIVER` / `HYBRID`.
