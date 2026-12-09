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

## 5. Multicaixas Wi-Fi (várias caixas com controle por caixa)
O Android não deixa um app comum enviar áudio para duas caixas Bluetooth clássicas (A2DP/SBC) ao mesmo tempo. Por isso, o modo **Multicaixas** usa a rede Wi-Fi: cada caixa extra fica conectada por Bluetooth a outro aparelho Android, que roda o app **SLT Receiver**.

1. Conecte uma caixa Bluetooth ao celular principal (ela toca pela aba **Este celular**).
2. Em cada outra caixa, use um Android 8 ou mais novo (um celular antigo serve) com o **SLT Receiver** instalado e conecte a caixa por Bluetooth a ele.
3. Coloque todos no mesmo Wi-Fi. No SLT Receiver, toque em **Iniciar**. A tela mostra o endereço do aparelho e um código de 6 dígitos.
4. No SLT Audio Hub, abra **Multicaixas**. Os receptores da rede aparecem em **Encontrados na rede**; toque em um (ou digite o endereço), informe o código e toque em **Adicionar**.
5. Em **Escolher músicas**, selecione arquivos do aparelho (MP3, M4A, FLAC, OGG, WAV) e toque em **Tocar**.
6. Cada caixa tem: liga/desliga, **Volume**, **Mudo**, **Solo**, canal (**Estéreo**, **L**, **R**, **Mono**), **Atraso** (0 a 1000 ms) e **Equalizador** de 3 bandas (graves 120 Hz, médios 1 kHz, agudos 8 kHz, ±12 dB). Os atalhos **Estéreo L/R**, **Todas em estéreo** e **Zerar EQ** ajustam todas de uma vez.
7. O áudio sai sincronizado pela rede (relógio estilo NTP e correção contínua de deriva). Cada caixa Bluetooth tem um atraso próprio de rádio; se uma estiver adiantada, aumente o **Atraso** dela até o som ficar alinhado.

Limites honestos: não há limite fixo de caixas, mas cada uma precisa de um aparelho Android. O tráfego é cifrado (AES-256-GCM) e fica restrito à rede local.

### Áudio de outros apps em segundo plano (0.6.0)

1. Adicione e conecte um ou mais SLT Receivers. Para duas caixas sincronizadas por captura, use dois Receivers; a saída original do celular principal não é uma caixa isolada.
2. Toque em **Usar áudio de outros apps**, permita o microfone e autorize a captura do Android. Esse consentimento é exigido pelo sistema e pode ser solicitado novamente em outra sessão.
3. Abra o player e deixe a música tocar. O serviço em primeiro plano mantém a captura e o envio com o Hub em segundo plano. Cada Receiver usa seu volume, EQ, canal e atraso próprios.
4. O app de origem também pode continuar tocando no celular principal. Silencie essa saída original para evitar eco; o Android não oferece ao app uma forma universal de separá-la e atrasá-la junto com os Receivers.
5. Toque em **Parar captura de outros apps** ou **Parar Áudio** para liberar imediatamente a captura. Nenhum áudio ou imagem da tela é salvo.

Spotify, YouTube e outros apps podem impedir captura ou conteúdo protegido. Nesse caso o Hub informa a indisponibilidade e não contorna DRM nem a política do app de origem. Arquivos locais continuam disponíveis sem captura de tela.

### Caixas Wi-Fi nas abas Caixas e Sincronia

- Na aba **Caixas**, o bloco **Caixas tocando juntas** mostra a caixa deste celular e cada caixa Wi-Fi. Cada uma tem volume, mudo, solo, canal (estéreo, L, R ou mono), atraso, equalizador e **Testar som**, que toca estalos só naquela caixa.
- Na aba **Sincronia**, deixe este celular onde você vai ouvir, em silêncio, e toque **Sincronizar automaticamente**. Cada caixa toca 8 estalos sozinha, o microfone mede quando o som chega e o app aplica o atraso que deixa todas juntas. Depois toque **Tocar estalos em todas**: se ainda ouvir eco, aumente alguns ms o atraso da caixa que soa primeiro.

### Se a caixa Wi-Fi não conectar

- Os dois celulares precisam estar no mesmo Wi-Fi. O app usa o Wi-Fi mesmo quando o celular também está com dados móveis ligados.
- No cartão da caixa, o SLT Audio Hub mostra o endereço deste celular. Ele deve começar igual ao do receptor (por exemplo, 192.168.1.x).
- Se o SLT Receiver foi reinstalado, o código de 6 dígitos muda. Use **Salvar e reconectar** no cartão da caixa com o código novo. O botão recria o socket mesmo sem mudar os campos e mostra a tentativa junto ao cartão. O Hub também tenta novamente sozinho quando todos os receptores estão offline.
- Se a rede tiver isolamento de clientes/AP ou firewall entre celulares, nenhum app consegue abrir essa comunicação; desative esse bloqueio no roteador. O Receiver mostra erro de porta/Wi-Fi em vez de fingir que está ouvindo.

### Compartilhar áudio da HyperOS e Auracast
- O **Compartilhar áudio** da HyperOS pode espelhar a mesma música em até duas caixas, sem EQ ou canal por caixa. Se tocar só em uma, a limitação é do sistema com aquela combinação de caixas, e o app não consegue contornar.
- O POCO X7 Pro declara suporte a **LC3 e Auracast** (LE Audio). O Auracast só é recebido por caixas e fones LE Audio/Auracast; caixas clássicas que aparecem com **SBC** não recebem. A transmissão Auracast é iniciada pelo próprio sistema, não por apps comuns.

## Sobre e atualização

Em **Sobre**, no Hub, e em **Sobre e atualização**, no SLT Receiver, confira a versão e o número de build. Os dois apps consultam seus metadados no portal ao abrir; o Hub também repete enquanto estiver em primeiro plano. **Verificar agora** repete a consulta. Quando houver um build publicado mais novo, **Baixar atualização** abre o APK correspondente no navegador. O instalador do Android confirma a instalação. Para manter os dados, instale por cima do APK assinado com o mesmo certificado. Atualize Hub e Receiver juntos.
