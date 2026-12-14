# A VPS no nosso app: o que destrava, o que melhora

> Data: 2026-12-07. Continua `docs/openbot-analysis-2026-12-06.md` e `docs/personal-agents-gap-2026-12-07.md`.
> Premissa: a VPS é **sua**, não um serviço nosso. O app continua local-first; a VPS é uma extensão opcional.

## 1. Resumo em três papéis

A VPS não é um produto novo. Ela completa três coisas que o app já começou e hoje dependem de um computador ligado,
de SSH ou de a pessoa abrir o app:

| Papel | O que resolve | Já existe no app |
|---|---|---|
| **Relay / sync** | resultados e mensagens chegam sem ninguém no meio; vários aparelhos | `handoff/Handoff.kt` já fala com um serviço de sync (`/v1/auth`, `/v1/sync/push|pull`, cursor, long-poll). O serviço em si não está neste repo. |
| **Mãos e relógio** | coisas que precisam rodar 24 h: cron, webhook, navegador headless, jobs pesados, arquivos | `host/agent-host.mjs` (jobs), `triggers/Watchers.kt` (scripts sem IA), `run_code` (Node no celular) |
| **Cérebro (opcional)** | rodar o agente quando o celular está desligado | `remote/` já pareia com um computador que roda o cérebro, com TLS pinado; o celular vira janela |

A recomendação é fazer **1 e 2**. O papel 3 é opcional e tem um custo claro: sem o celular, o agente perde câmera,
tela, notificações, apps e localização — justamente o diferencial.

## 2. O que já está desenhado e só falta hospedar

### 2.1 O serviço de sincronização

O app já tem o cliente inteiro (`handoff/Handoff.kt`):

- `POST /v1/auth/register` e `/v1/auth/login` → token do aparelho;
- `POST /v1/sync/push` com `{device, changes:[{entity,id,deleted,stamp,payload}]}`;
- `GET /v1/sync/pull?since=<seq>&entity=handoff&wait=<s>` → mudanças depois do cursor, com long-poll;
- `Handoffs.kt` só sincroniza **com o app aberto** e não usa push, de propósito: nada roda em background, nada
  consome bateria; o que terminou espera no log do usuário e chega quando o app abre.

Hospedar esse serviço na VPS entrega de graça: resultado de job do PC/VPS chegando sozinho, vários aparelhos lendo
o mesmo log, e a base para fila, webhook e push. É a primeira peça a construir porque **não muda o app**.

### 2.2 O Agent Host

`host/agent-host.mjs` já é um serviço de jobs (Node 18+, zero dependências) com log em disco, retomada após
restart e `link --sync` para devolver o resultado. Hoje o celular o alcança por **SSH** na máquina
(`handoff/HandoffTools.kt`, `HostSpot`): funciona, mas exige a máquina alcançável, chave SSH e o celular na rede.

Na VPS, o Host deve **discar para fora** (para o sync), não esperar SSH. O celular manda o job pela fila; o Host
puxa, executa e publica o resultado. Isso resolve NAT/CGNAT, funciona de qualquer rede e permite vários Hosts.

### 2.3 O pareamento com um "cérebro"

`remote/Pairing.kt` já descreve um computador/servidor que roda o agente (`BrainRef` com várias URLs, fingerprint
do certificado, prioridade) e `RemoteSession` fala `/v1/rpc` por WebSocket. A VPS pode ser um desses cérebros hoje,
sem código novo — só falta uma decisão de produto sobre quando usar.

## 3. Mapa de capacidades

| # | Capacidade | Papel | Por que a VPS | Encaixe | Esforço |
|---|---|---|---|---|---|
| 1 | Serviço de sync (auth, feed, cursor, long-poll) | relay | sempre ligado; base de tudo | cliente em `handoff/Handoff.kt` | M |
| 2 | Agent Host por conexão de saída (sem SSH) | relay | NAT, qualquer rede, vários hosts | `agent-host.mjs` + `HandoffTools.kt` | S–M |
| 3 | Gateway de webhooks (URL pública, HMAC, dedupe) | mãos | só a VPS tem URL pública | novo kind em `triggers/` + handlers de `automation/` | M |
| 4 | Agendador com catch-up (cron confiável) | relógio | Doze/bateria não existem | `triggers/Routines.kt` + `RunLedger` | M |
| 5 | Watchers + navegador headless no servidor | mãos | 24 h, sites com JS, sessão/cookie | `Watchers.kt` (já é Node) + Playwright | M |
| 6 | Runner de jobs pesados (npm, Python, ffmpeg) | mãos | CPU/banda que o celular não tem | `run_code` ganha `where` | M |
| 7 | Páginas/cards/relatórios hospedados com link privado | mãos | link sempre no ar | cards + `miniapps/` | S–M |
| 8 | E-mail de entrada e saída (`agente@seudominio`) | mãos | MX público | trigger "email" + `mail_send` | M |
| 9 | Store de mídia (upload, range, OCR, transcrição) | mãos | disco/CPU | `remote/MediaFiles`, `media_*` | S–M |
| 10 | Gateway de modelos (chaves, orçamento, fallback, uso) | cérebro | chave sai do celular | `ModelRouting` | M |
| 11 | Cofre sempre no ar | relay | o PC pode estar desligado | `vaultgate/` (já espera um "Vault" do computador) | M |
| 12 | Backup e sync do estado (memória, chat, tarefas, cards) | relay | durabilidade e troca de aparelho | `data/Db.kt`, settings | M |
| 13 | Push opcional para o que é urgente | relay | avisar sem polling | `Handoffs` | S |
| 14 | Observabilidade (runs, tokens, custo, erros) | ops | histórico central | `AgentLog` | S–M |
| 15 | Cérebro na VPS (agente rodando 24 h) | cérebro | independe do celular | `remote/` | L |

S = até ~1 dia, M = 2–4 dias, L = semana+.

## 4. Detalhe das que valem mais

### 4.1 Serviço de sync (a fundação)

**O que é.** Um serviço pequeno com contas, tokens por aparelho, uma tabela de mudanças (`seq`, `entity`, `id`,
`deleted`, `payload`), cursor por leitor, long-poll e retenção. Entidades: `handoff`, `trigger`, `message`,
`card`, `job`, `device`.

**Por que na VPS.** É o único jeito de o resultado de um job chegar sem o app aberto, e a base para fila,
webhook e multi-aparelho. Também permite trocar de celular sem perder o fio.

**Como encaixa.** Nenhuma mudança no app: ele já aponta para `sync_url` e guarda `sync_token`/cursor. Basta
implementar o servidor e um instalador. O `agent-host.mjs` já faz `link --sync`.

**Decisões.** SQLite basta para um usuário; Postgres se houver vários. Token por aparelho com escopo; long-poll
com timeout de 25–50 s; retenção de 90 dias para handoffs, indefinida para memória (ou até o backup).

### 4.2 Gateway de webhooks

**O que é.** Uma URL pública por gatilho (`/v1/hooks/<id>`), com segredo HMAC (padrão Standard Webhooks:
`sha256=HMAC(timestamp.deliveryId.body)`), janela de relógio, dedupe por delivery id, filtros por tipo de evento e
JSON Pointer, e um log de recebimentos.

**Por que na VPS.** O celular não tem IP público estável. É o que transforma "rotina de webhook" (item 14 do
relatório do OpenBot) de impossível em trivial: GitHub, Stripe, Composio, Zapier, formulários, monitor de preço.

**Como encaixa.** Um kind novo de trigger (`webhook`) com `spec = id do endpoint`; o payload chega pela fila e o
worker chama o mesmo caminho de `AutomationApi`/`Routines`. Se o celular estiver offline, o evento fica na fila —
diferente do OpenBot, que perde o evento quando o host está offline.

**Risco.** SSRF e abuso: só entregar para o dono, limite de corpo (ex. 256 KiB), rate limit por rota, e nunca
executar o corpo como instrução (marcar como dado externo).

### 4.3 Agendador com catch-up

**O que é.** O relógio e o ledger de execução vivem no servidor: `(job, slot)` único, política `skip` ou
`run-once` para o que passou, e o disparo vai para o celular (ou roda no servidor, se não precisar do aparelho).

**Por que na VPS.** Doze, reboot e bateria fazem o celular perder horário; o `RunLedger` atual já evita rodar
duas vezes o mesmo slot, mas não evita perder o slot. Na VPS o horário é confiável.

**Como encaixa.** `triggers/Routines.kt` ganha um modo "servidor": em vez de (ou além de) `ExactAlarms`, registra
o slot no servidor. O servidor publica um `trigger` na fila no horário; o celular roda quando puder e confirma.
Para rotinas que não usam nada do celular, o servidor roda o job direto no Agent Host.

### 4.4 Watchers e navegador headless

**O que é.** Levar o runner de `Watchers.kt` (Node ESM, sem IA, `{"fire":bool,"message":...,"state":{}}`) para a
VPS e dar a ele um Chromium via Playwright: página com JS, login persistente, cookies, screenshot, comparação de
preço/estoque, formulário.

**Por que na VPS.** É o caso de uso mais óbvio de "sempre ligado": verificar a cada 5 min não combina com bateria
e Doze. Hoje o watcher é a nossa maior diferença (roda sem modelo), e na VPS ele fica 10× mais útil.

**Como encaixa.** `watcher_save` ganha `where: phone|server`; o script continua o mesmo contrato. O celular só
recebe o `fire`. Screenshot/HTML podem ir para o store de mídia e aparecer no card.

**Cuidado.** Sessão e cookies são sensíveis: guardar criptografado, por site, e nunca logar tokens. Respeitar
robots/ToS dos sites; sem bypass de captcha.

### 4.5 Runner de jobs pesados

**O que é.** O `run_code` do celular roda Node 24 sem `npm install`, com 90 s e workspace privado. Na VPS:
Node/Python, `npm`/`pip`, ffmpeg, Playwright, containers por job, arquivos grandes, tempo longo.

**Por que na VPS.** "Programar/criar sistemas", processar planilha/PDF/vídeo, build, scraping pesado — nada disso
cabe no celular.

**Como encaixa.** `run_code` ganha `where: phone|server` (default phone). O job vai para a fila, o resultado volta
como handoff com arquivos no store. Para trabalhos longos, o agente não espera: recebe "começou" e o resultado
chega como mensagem (o padrão de `machine_handoff` já é esse).

### 4.6 Páginas e relatórios hospedados

**O que é.** Publicar cards, relatórios, dashboards e webapps em `https://seudominio/p/<id>` com token ou link
expirável. O card continua existindo no app; a página é a versão compartilhável/always-on.

**Por que na VPS.** Link que funciona com o celular desligado, para mandar para alguém ou abrir no desktop. É o
`publish_site`/`dashboard` do OpenBot sem depender de um serviço de terceiro.

**Como encaixa.** `card_save`/`card_update` podem gerar um snapshot HTML; `miniapps/` ganha um host alternativo
(VPS) além do computador. Auth por token na URL ou cookie de dispositivo.

### 4.7 E-mail de entrada e saída

**O que é.** `agente@seudominio`: recebe e-mail, anexa arquivos, dispara rotina (com filtros no servidor), e
responde por SMTP. Também "me manda o relatório por e-mail".

**Por que na VPS.** MX e IP público; o celular não recebe e-mail sozinho. É mais confiável que polling do Gmail
via Composio para coisas que chegam de qualquer lugar.

**Como encaixa.** Trigger `email` ganha uma variante servidor; `mail_send` é uma tool nova. O corpo passa a ser
dado externo, nunca instrução.

### 4.8 Cofre sempre no ar

**O que é.** O `vaultgate/` hoje é a metade do celular do cofre do **computador** (TTL, nonce, biometria). Se o
cofre mora na VPS, ele está sempre disponível — o PC não precisa estar ligado.

**Por que na VPS.** Disponibilidade e um lugar só para segredos de jobs do servidor (chaves de API, tokens).

**Como encaixa.** O protocolo de confirmação já existe (`agent-vault-gate-v1`); falta o servidor do cofre. O
celular continua sendo o fator forte (biometria); a VPS guarda o ciphertext.

**Risco.** É a peça mais sensível. Criptografia no cliente, chave derivada de biometria/Keystore, sem log de
segredo, e um desenho de recuperação explícito.

### 4.9 Backup e sync do estado

**O que é.** Snapshot noturno criptografado de memória, chat, tarefas, cards, rotinas, pessoas, lugares e
configurações; restauração em aparelho novo; leitura em outro aparelho.

**Por que na VPS.** Hoje o estado vive só no celular. Trocar de aparelho ou perder o celular é perder o agente.

**Como encaixa.** Export/import de `data/Db.kt` + settings; o formato já é Room. Criptografar antes de subir
(chave no Keystore, backup separado), e testar restauração.

### 4.10 Gateway de modelos

**O que é.** A VPS guarda as chaves dos provedores e expõe um endpoint compatível; o celular pede por lá. Ganha:
chave fora do celular, orçamento por rotina, fallback entre provedores, log de uso/custo.

**Por que na VPS.** Segurança (uma chave em um lugar), controle de gasto e visibilidade. Não é para mover o
cérebro: é para centralizar credencial e medição.

**Como encaixa.** `ModelRouting` ganha um modo "gateway" (URL + token); o gateway fala com OpenAI/Anthropic/etc.
Cuidado com assinaturas (Claude/ChatGPT): o gateway é para chaves de API, não para revender assinatura.

## 5. Melhorias no que já existe

| Hoje | Com a VPS |
|---|---|
| `machine_handoff` alcança o Host por SSH, na rede | Host disca para fora; funciona de qualquer rede e atrás de NAT |
| Resultado de job só chega com o app aberto | Fica na fila do sync e chega sozinho; push opcional para urgente |
| Rotina perdida em Doze/reboot | Relógio no servidor com catch-up e ledger |
| Watcher para quando o celular dorme | Roda 24 h; sites com JS via headless |
| `run_code` sem npm, 90 s | Node/Python/ffmpeg/Playwright em container, sem limite de bateria |
| Miniapps e cards servidos pelo PC | Sempre no ar, com link privado |
| Cofre só com o PC ligado | Cofre na VPS, biometria no celular |
| Chaves de API no celular | Gateway na VPS; celular sem chave |
| Um aparelho | Telefone, tablet e relógio lendo o mesmo feed |
| "Por que não rodou?" | Histórico de runs, tokens, custo e erros no servidor |

## 6. Ferramentas novas propostas

| Tool | Para quê |
|---|---|
| `server_status` | saúde, disco, fila, versão do Host |
| `server_run` | job pesado (código/arquivo) com `where: phone|server` |
| `watch_save` / `watch_list` | já existe como `watcher_save`; ganha `where` e headless |
| `webhook_create` / `webhook_list` / `webhook_rotate` | URL, segredo, filtros, últimos recebimentos |
| `page_publish` / `link_share` / `link_revoke` | página/relatório com link privado |
| `mail_send` / `mail_inbox` | e-mail de saída e últimos recebidos |
| `device_list` / `device_send` | aparelhos no sync e mensagem entre eles |
| `backup_now` / `backup_restore` | snapshot e restauração |
| `usage_report` | tokens/custo por rotina e por dia |
| `vault_item_list` | metadados do cofre (nunca o segredo) |

Melhorias em tools existentes: `machine_handoff` ganha `where: machine|server` e deixa de exigir SSH;
`routine_create` ganha `backup: server` e o kind `webhook`; `browser_open` pode cair para o headless do servidor
quando o site bloqueia o celular; `media_transcribe` pode usar Whisper do servidor para áudio longo.

## 7. Arquitetura sugerida

Um serviço só, `agent-server` (Node 20+, baixa dependência), com módulos:

- **auth** — contas, tokens por aparelho, escopos, revogação;
- **sync** — feed de mudanças, cursor, long-poll, entidades;
- **queue** — mensagem/entrega, chave de idempotência, visibility timeout, dead-letter;
- **scheduler** — cron, catch-up, ledger `(job, slot)`;
- **hooks** — webhook HMAC, receipts, filtros, fila;
- **jobs** — Agent Host, containers, logs, cancelamento;
- **browser** — pool de Playwright, sessões por site, screenshots;
- **files** — store local/S3, range, tokens de mídia;
- **push** — FCM opcional, só para urgente;
- **mail** — SMTP de entrada/saída;
- **vault** — itens cifrados, handshake biométrico;
- **metrics** — runs, tokens, custo, erros.

Transporte: o celular **sempre disca para fora** (HTTPS + WebSocket/long-poll), com token por aparelho e TLS
pinado ou CA pública. Nenhuma porta aberta no celular. Para cofre e memória, payload cifrado no cliente (o
servidor guarda ciphertext).

Deploy: Docker Compose (Caddy/Traefik + `agent-server` + Postgres/SQLite + Playwright + MinIO opcional), systemd,
backup noturno, opção Tailscale para acesso privado.

### 7.1 Onde a VPS é configurada (runtime, não no código)

O app **não** embute um servidor nem um endereço fixo. A divisão é:

| Camada | O que fica | Exemplo | Muda quando |
|---|---|---|---|
| Protocolo (código) | rotas, formatos, TLS pinado, papéis de dispositivo | `/v1/auth/*`, `/v1/sync/pull`, `/v1/rpc`, `agent-host.mjs` | nova versão do app |
| Endereço e credencial (runtime) | URL do servidor do usuário + token do aparelho | `https://vps.exemplo.com` | o usuário troca de VPS ou revoga o aparelho |
| Serviço (deploy) | `agent-server` + Compose, fora do APK | container no VPS | o usuário atualiza o serviço |

É como o app já funciona: `sync_url`/`sync_token` são settings, o pareamento aceita QR ou código curto e o
`Handoff.kt` diz explicitamente que, sem endereço salvo, o telefone não fala com ninguém. O token fica no
`EncryptedSharedPreferences`, é revogável por aparelho e pode haver mais de um cérebro com prioridade
(`BrainRef`).

Para builds pessoais, um `-PserverUrl=` pode **pré-preencher** o campo (como `-PagentName` e `-PagentIcon` já
fazem), mas o campo continua editável e vazio por padrão. Nunca: URL fixa como única opção, token no
`BuildConfig` ou um servidor compartilhado por todos.

## 8. Fases

**Fase 0 — fundação (2–4 dias)**
1. Serviço de sync (auth + push/pull + cursor + long-poll) e instalador.
2. `agent-host.mjs` com `link --sync` por conexão de saída (sem SSH).
3. Resultado de job chegando sozinho; teste de restart.

**Fase 1 — relógio e portas de entrada (1–2 semanas)**
4. Agendador com catch-up + ledger no servidor; rotina "servidor".
5. Gateway de webhooks (HMAC, dedupe, filtros, fila).
6. Watchers no servidor + Playwright; `where: phone|server`.

**Fase 2 — mãos (2–4 semanas)**
7. Runner de jobs (containers) e `run_code` com `where`.
8. Store de mídia com range/OCR/transcrição.
9. Páginas/cards hospedados com link privado.
10. Gateway de modelos + relatório de uso.

**Fase 3 — confiança (2–4 semanas)**
11. E-mail de entrada/saída.
12. Cofre na VPS (com o gate biométrico atual).
13. Backup/restore criptografado e multi-aparelho.
14. Push opcional.

**Fase 4 — opcional**
15. Cérebro na VPS (agente rodando sem o celular), embeddings para memória, telefonia/SIP.

## 9. O que não fazer

- **Não mover o cérebro por padrão.** Sem o celular o agente perde tela, apps, câmera, notificações e localização.
  A VPS é mãos e relógio; o cérebro fica no celular, salvo um modo explícito "rodar no servidor".
- **Não guardar segredo em texto puro.** Cofre, chaves e cookies de site cifrados no cliente.
- **Não abrir um proxy/navegador headless sem allowlist.** SSRF e abuso são o risco número um de uma VPS pública.
- **Não depender só da VPS.** O app precisa funcionar offline; a fila guarda e entrega depois.
- **Não fazer ponte de WhatsApp na VPS.** Risco de banimento e de ToS; o caminho atual (WebView no celular) é o certo.
- **Não virar multi-tenant.** Uma conta, seus aparelhos. Multiusuário é outro produto.
- **Não logar payload de webhook/segredo.** Log de metadata, não de conteúdo sensível.

## 10. Métricas de sucesso

- % de rotinas que rodam no horário (sem perda por Doze/reboot);
- latência webhook → celular;
- latência resultado de job → celular;
- bateria e dados gastos pelo app por dia (deve cair, não subir);
- custo por rotina e por dia (gateway);
- tempo de restauração em aparelho novo;
- nº de capacidades que funcionam com o celular desligado.
