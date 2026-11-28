# Jukebox do bar: YouTube no Chromecast com fila por QR code

## Como funciona

```
 Clientes (celular)  --Wi-Fi-->  Celular/tablet do bar (app Jukebox)  --Cast-->  Chromecast na TV
 escaneiam o QR,                 guarda a fila, abre o site da fila        toca o YouTube e mostra
 buscam e adicionam              e manda a próxima música para a TV        o QR e as próximas da fila
```

- **Clientes:** abrem `http://IP-do-aparelho:8080`, buscam a música e tocam em "+ Fila".
- **Dono:** abre `http://IP-do-aparelho:8080/admin` com senha para pular, pausar, reordenar, remover e limpar a fila.
- **TV:** sem música na fila, mostra um QR code grande. Tocando, mostra o QR pequeno e as próximas 5 músicas.

---

## Passo a passo (feito uma vez só, cerca de 40 minutos)

### 1. Coloque o projeto no GitHub
1. Crie uma conta gratuita em github.com.
2. Crie um repositório novo e **público**, por exemplo `jukebox`. Precisa ser público para o GitHub Pages funcionar no plano grátis.
3. Envie todos os arquivos desta pasta, incluindo a pasta oculta `.github`.
   - O jeito mais fácil é o **GitHub Desktop**: clone o repositório vazio, copie os arquivos para dentro, faça o *Commit* e depois o *Push*.
   - Se usar o upload pelo navegador, arraste as pastas. Confira se `.github/workflows/build.yml` subiu, porque muitos sistemas escondem pastas que começam com ponto.

### 2. Baixe o APK
1. No repositório, abra a aba **Actions**. O processo "Gerar APK" roda sozinho a cada envio e leva cerca de 5 minutos.
2. Quando aparecer o ✅, clique na execução e baixe **jukebox-apk** em *Artifacts*. É um .zip com o `app-debug.apk` dentro.
3. Se aparecer o ❌, clique na execução, copie o erro e me mande que eu corrijo.

### 3. Publique a tela da TV (GitHub Pages)
1. No repositório, vá em **Settings → Pages**.
2. Em *Source*, escolha "Deploy from a branch". Depois escolha a branch `main` e a pasta `/docs` e salve.
3. Depois de 1 ou 2 minutos, a tela estará em:
   `https://SEU-USUARIO.github.io/jukebox/receiver.html`

### 4. Registre o app no Google Cast (custa US$ 5, uma vez só)
1. Acesse **cast.google.com/publish** e pague a taxa única de registro de desenvolvedor.
2. Clique em **Add new application → Custom Receiver**.
3. Dê um nome qualquer e cole a URL do passo 3 em *Receiver Application URL*.
4. Salve e anote o **Application ID**, que tem 8 caracteres (por exemplo `A1B2C3D4`).
5. Escolha uma das opções:
   - **Opção A (recomendada para começar):** em **Add new device**, cadastre o número de série do Chromecast, que está atrás do aparelho ou na caixa. Espere cerca de 15 minutos e reinicie o Chromecast tirando ele da tomada.
   - **Opção B:** clique em **Publish** no app. Assim ele funciona em qualquer Chromecast, sem cadastrar o aparelho.

### 5. Crie a chave da API do YouTube (grátis)
1. Acesse **console.cloud.google.com** e crie um projeto.
2. Em *APIs e serviços → Biblioteca*, ative a **YouTube Data API v3**.
3. Em *Credenciais*, clique em **Criar credenciais → Chave de API**.
4. Por segurança, edite a chave e, em *Restrições de API*, deixe marcada só a YouTube Data API v3. **Não** escolha a restrição "Apps Android", porque o app chama a API de um jeito que essa restrição bloqueia.

### 6. Instale e configure o app
1. Passe o APK para o celular ou tablet do bar e instale. O Android vai pedir para liberar "instalar apps desconhecidos".
2. Abra o app e preencha o nome do bar, a chave da API, o ID do Cast e a senha do painel.
3. O ID do Cast (B438C1D1) já vem preenchido. Toque em **Salvar** e depois **feche o app completamente** (tire da lista de apps recentes) e abra de novo.
4. Toque no ícone de transmitir ⧉ e escolha o Chromecast. A TV mostra o QR code.

---

## Modos da TV (configurações do app)
- **App oficial do YouTube (padrão):** a TV abre o app do YouTube e o Jukebox o controla como um controle remoto. A TV mostra a tela normal do YouTube, sem o QR code (use o QR do celular ou imprima). Para tentar usar sua conta **Premium**: primeiro transmita qualquer vídeo pelo app do YouTube logado na sua conta, depois conecte o Jukebox ao Chromecast. Usa um protocolo não oficial do YouTube, que pode mudar.
- **Tela do bar:** a TV mostra a tela própria (logo, QR code, próximas músicas). Precisa do ID do Cast registrado (passo 4).

Para trocar de modo: escolha nas configurações, toque em Salvar, desligue o jukebox pela notificação e abra o app de novo.

## Para usar no dia a dia
- O aparelho do bar precisa ficar **carregando** e no **mesmo Wi-Fi dos clientes**. Pode minimizar o app: ele segue funcionando enquanto a notificação "Jukebox ativo" aparecer. Em Configurações → Apps → Jukebox → Bateria, escolha **Sem restrições**.
- ⚠ **Wi-Fi de visitantes:** muitos roteadores isolam os aparelhos da rede de visitantes ("isolamento de AP" ou "client isolation"). Se os clientes escanearem o QR e a página não abrir, coloque o aparelho do bar e o Chromecast na mesma rede dos clientes e desligue esse isolamento no roteador.
- Deixe o IP do aparelho fixo (reserva de DHCP no roteador). Assim o QR code impresso não muda.
- A cota grátis da API dá cerca de **100 buscas novas por dia**. Buscas repetidas não gastam cota. Se a cota acabar, a página avisa e o cliente pode colar o link do YouTube na própria busca, o que gasta quase nada.
- Vídeos que o dono bloqueou para tocar fora do YouTube são pulados automaticamente. A busca já tenta filtrar esses vídeos.

## Arquivos
| Arquivo | O que faz |
|---|---|
| `app/.../MainActivity.kt` | Tela do app: QR code, botão do Cast, configurações |
| `app/.../JukeboxServer.kt` | Site local da fila (porta 8080) |
| `app/.../QueueManager.kt` | Lógica da fila |
| `app/.../CastBridge.kt` | Comunicação com o Chromecast |
| `app/.../YouTubeApi.kt` | Busca no YouTube |
| `app/src/main/assets/web/index.html` | Página dos clientes e painel do dono |
| `docs/receiver.html` | Tela que aparece na TV |
