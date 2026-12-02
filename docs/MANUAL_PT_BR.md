# Manual de Uso — SLT Audio Hub (pt-BR)

## 1. Primeiros passos e compartilhamento simples (Modo Festa)
1. Ligue suas caixas Bluetooth e pareie-as normalmente nas configurações do seu **POCO X7 Pro** (ou outro Android 12+).
2. Abra o **SLT Audio Hub** e conceda a permissão de **Dispositivos próximos (`BLUETOOTH_CONNECT`)** quando solicitado.
3. Na aba **Caixas**, todas as caixas conectadas no Bluetooth (A2DP / LE Audio) aparecem agrupadas no topo em **Caixas Conectadas Agora**. Toque em **Selecionar Todas Conectadas** e depois em **Configurar Compartilhar Áudio (HyperOS)**. O app tenta adicionar as rotas públicas disponíveis sem transferir a saída atual; se a ROM não expuser essa operação, abrirá o Bluetooth do sistema.
4. Em **Caixas**, marque as caixas e toque em **Verificar ou configurar compartilhamento**. Se o Android não oferecer adição à rota atual, abra **Compartilhar áudio** nos detalhes de uma caixa em **Configurações Bluetooth**. A HyperOS pode indicar uma caixa como **Ativo** e outra como **Compartilhando áudio**. Preserve a saída principal.
5. Inicie uma faixa, volte para **Caixas** e confira o som em cada caixa. O app atualiza as rotas ao retornar e usa a política de mídia do Android, o MediaRouter2 e o estado A2DP reportado. A prova acústica `T1` continua necessária para verificar a reprodução simultânea.
5. Na aba **Player** ou **Início**, toque um arquivo local (SAF) ou ative a chave **Manter Central Ativa em 2º Plano** para abrir **YouTube, Spotify, Deezer** ou qualquer outro player do celular com gerenciamento Bluetooth e EQ/limiter ativos na barra de notificações (sem roubar foco de áudio dos players externos).

> **Botão de Emergência:** em qualquer tela, o botão superior **Parar Áudio** interrompe imediatamente reprodução, teste de som, sinais de calibração e serviço em segundo plano, devolvendo o estado seguro.

## 2. Sincronização acústica guiada (SLT Sync — 12 sinais)
1. Posicione as caixas no ambiente e coloque o celular na **posição principal de escuta**. Mantenha o ambiente silencioso e o aparelho imóvel.
2. Abra a aba **Sincronia**, selecione o grupo e toque em **Calibrar (12x)** em cada caixa:
   - O motor executa um fluxo **full-duplex contínuo de 48 kHz** com pré-aquecimento A2DP (`400 ms`), janela de captura de `2,0 s` por estímulo (suportando latências Bluetooth SBC acima de `850 ms` sem overflow de microfone) e filtro passa-faixa `420–6800 Hz` em Rust para rejeitar ruído grave de ambiente.
   - Use **Ouvir Prévia Segura** para confirmar que o sinal (`-24 dBFS` padrão, ajustável até `-6 dBFS`) está claramente audível.
   - No modo compartilhado OEM com 2+ caixas, abaixe temporariamente o volume físico das outras caixas (sem desconectar o Bluetooth) ao medir cada caixa individualmente.

## 3. Teste de Som & Equalizador Individual (Aba `Teste & EQ`)
1. Após configurar caixas, sincronia, canais e motion, abra a aba **Teste & EQ**.
2. Toque em **Tocar Música de Teste (Loop)** para ouvir a faixa procedural de banda completa (**baixo, bateria, guitarra base à esquerda e guitarra solo à direita em estéreo**), ou alterne entre *Só Bateria & Baixo*, *Só Guitarras Estéreo* e *Verificação L / R*.
3. Use os botões **Ouvir Todas**, **Solo (Só esta caixa)** e **Mutar** para comparar cada caixa, ajuste o **Volume individual** (`-24` a `+6 dB`), faça o ajuste fino de sincronia (`±0,5 / ±1,0 ms`) e regule o **Equalizador individual de 3 bandas (Graves 110 Hz, Médios 1,1 kHz, Agudos 5,5 kHz)** ou presets rápidos.
4. Toque em **Salvar Ajustes Finos e EQ no Grupo** e ative **Manter Central Ativa em 2º Plano** para usar YouTube, Spotify ou Deezer com a configuração pronta.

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


## Sobre e atualização

Em **Sobre**, confira a versão e o número de build. O app consulta o portal ao abrir e enquanto estiver em primeiro plano. **Verificar agora** repete a consulta. Quando houver um build publicado mais novo, **Baixar atualização** abre o APK no navegador. O instalador do Android confirma a instalação. Para manter os dados, instale por cima do APK assinado com o mesmo certificado.
