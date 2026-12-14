# Subir o servidor no seu VPS com Docker + Dokploy

> Resposta prática para "como isso rodaria na minha VPS". O serviço ainda não existe no repo; este é o desenho de
> deploy e o contrato que o app já espera (`handoff/`, `remote/`).

## 1. O que é o serviço, exatamente

Não é o app inteiro na nuvem. É **um container** com uma API HTTP + WebSocket e alguns workers:

| Papel | O que faz | Precisa de domínio público? |
|---|---|---|
| `agent-server` | auth por aparelho, sync (pull/push), fila, agendador, recepção de webhooks, métricas | sim |
| `agent-host` (opcional) | roda Claude Code/Codex/OpenCode e jobs pesados; **disca para fora** para o server | não |
| `playwright` (opcional) | navegador headless para sites que o celular não abre | não |
| `postgres` (opcional) | troca o SQLite quando há muitos dispositivos/histórico | não |
| `minio` (opcional) | arquivos grandes/mídia | não |

O celular continua sendo o app e a interface. O VPS é relógio, fila, URL pública e músculo.

## 2. Como o Dokploy entra

O Dokploy já é um gerenciador de Docker com Traefik e Let's Encrypt. Você não escreve Caddy nem mexe em
`iptables`: cria um projeto, um serviço, aponta o domínio e ele cuida do TLS e do proxy.

Fluxo:

1. **Projeto** `agent` → **Environment** `prod`.
2. **Application** (imagem Docker) ou **Compose**.
3. Porta interna `8080`, domínio `agent.seudominio.com`, HTTPS ligado.
4. Variáveis de ambiente e volume `/data`.
5. Deploy. O Dokploy puxa a imagem, sobe o container, emite o certificado e roteia.

Para atualizar: nova tag de imagem + redeploy (ou webhook de git, se preferir build na VPS). O Dokploy mostra
logs, terminal, uso de CPU/RAM e permite agendar backup do volume.

### Opção A — imagem pronta (recomendada)

No Dokploy: Application → Docker Image → `ghcr.io/<voce>/agent-server:latest` → porta `8080` → volume
`agent-data:/data` → variáveis → domínio.

### Opção B — Compose

```yaml
services:
  server:
    image: ghcr.io/<voce>/agent-server:latest
    restart: unless-stopped
    environment:
      PUBLIC_URL: https://agent.seudominio.com
      DATA_DIR: /data
      JWT_SECRET: ${JWT_SECRET}
      ADMIN_EMAIL: voce@seudominio.com
      # opcional: push para o celular fechado
      FCM_SERVICE_ACCOUNT: /run/secrets/fcm.json
    volumes:
      - agent-data:/data
    expose:
      - "8080"          # sem "ports:"; o Dokploy/Traefik roteia
    healthcheck:
      test: ["CMD", "curl", "-fsS", "http://127.0.0.1:8080/health"]
      interval: 30s
      timeout: 5s
      retries: 3

  # só se quiser o "cérebro"/jobs rodando na própria VPS
  host:
    image: ghcr.io/<voce>/agent-host:latest
    restart: unless-stopped
    environment:
      SYNC_URL: https://agent.seudominio.com
      SYNC_TOKEN: ${HOST_TOKEN}
      DEVICE_NAME: vps
    volumes:
      - agent-workspaces:/workspaces
    depends_on: [server]

volumes:
  agent-data:
  agent-workspaces:
```

Regras: o `server` **não** publica porta; o domínio é configurado no Dokploy apontando para o serviço e a porta
`8080`. O `host` não tem domínio — ele inicia a conexão para o `server` (como o `agent-host.mjs link --sync` já
faz). Nada de SSH entre celular e VPS.

## 3. O que o celular faz

Em **Settings > Servidor**:

1. cola `https://agent.seudominio.com`;
2. **Criar conta** (primeiro uso) ou **Entrar** — vira um token de aparelho;
3. **Testar** (chama `/health` e `/v1/auth/me`);
4. escolhe o que usar: webhooks, watchers, jobs, páginas, cofre, backup;
5. pode revogar o aparelho e voltar para **"só este celular"** a qualquer momento.

Sem endereço salvo, o app não fala com ninguém — é o comportamento atual do `HandoffStore`.

## 4. O que muda no dia a dia

| Recurso | Sem servidor | Com servidor |
|---|---|---|
| Rotina às 07:00 | alarme do Android; pode atrasar no Doze | cron no VPS entrega na hora; celular só recebe |
| Webhook do GitHub/Stripe | não existe | URL pública + HMAC + fila |
| Watcher de preço | script Node no celular, a cada 15 min | roda a cada minuto no VPS, com histórico |
| Site que exige navegador | WebView do celular | Playwright no VPS, sem gastar bateria |
| Job pesado (`npm install`, ffmpeg, Python) | limitado ao runtime do celular | container no VPS, resultado volta como arquivo |
| Resultado de job com app fechado | espera abrir | fila guarda e entrega ao abrir (ou push) |

## 5. Se não houver VPS

Nada quebra: os recursos de servidor ficam desligados e o app continua local. Alternativas, na ordem:

1. **PC ligado** com o mesmo container (LAN ou Tailscale) — é o `agent-host` de hoje;
2. **VPS barata** (1 vCPU/1 GB já roda sync + cron + webhooks);
3. **Tailscale/Cloudflare Tunnel** se a VPS não tiver IP público ou domínio;
4. **sem Docker**: o serviço pode sair como binário único + systemd, mas o Dokploy já exige Docker.

Não existe um servidor compartilhado "nosso": cada usuário aponta para o seu. Isso mantém a licença MIT, a
privacidade e a promessa de que ninguém precisa de conta em serviço de terceiro.

## 6. Dimensionamento

| Serviços | vCPU | RAM | Disco |
|---|---|---|---|
| sync + cron + webhooks | 1 | 512 MB–1 GB | 10 GB |
| + Playwright | 1–2 | 2 GB | 20 GB |
| + agent-host (Claude/Codex) | 2 | 4 GB | 40 GB |
| + Postgres/MinIO | 2 | 4 GB | 80 GB |

Para um usuário só, SQLite no volume resolve; Postgres só vale se houver muitos aparelhos ou histórico grande.

## 7. Segurança mínima

- Só 443 exposto; o resto fica na rede interna do Docker.
- Token por aparelho, com escopo e revogação; `JWT_SECRET` gerado no Dokploy.
- Webhooks: HMAC (`sha256=HMAC(ts.deliveryId.body)`), janela de 5 min, dedupe por delivery id, corpo limitado.
- Rate limit em auth e webhooks; logs sem segredo.
- Cofre e memória: ciphertext no servidor, chave no celular (o servidor não lê).
- Fetch/Playwright com allowlist e bloqueio de IP privado (SSRF).
- Backup do volume agendado no Dokploy; testar restore uma vez.
- Atualização = nova imagem + redeploy; migração roda no boot com healthcheck.

## 8. Ordem de implantação

1. `server` com auth + sync + `/health` (o app já tem o cliente).
2. `agent-host` discando para o server (sem SSH); teste de job que termina com o app fechado.
3. Cron + webhooks com HMAC e fila.
4. Watchers/Playwright e runner de jobs.
5. Páginas, e-mail, cofre, backup, métricas.

O passo 1 e 2 já provam o modelo inteiro: o celular configura uma URL, o resultado chega sozinho, e nada fica
exposto no celular.
