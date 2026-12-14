# Servidor pessoal na VPS — spec

> Status: proposta fechada para revisão. Nada implementado.
> Escopo: o serviço que roda na **sua** VPS para dar ao app o que o celular não consegue: estar sempre ligado,
> ter URL pública, rodar trabalho pesado e acordar o telefone.
> Fora de escopo: o sistema de casa/família. Esse já tem spec próprio
> (`docs/specs/2026-11-28-familia-e-contador-design.md`) e **não** é duplicado aqui.

## 1. Decisões fechadas

| # | Decisão | Escolha |
|---|---|---|
| 1 | Runtime do servidor | **Bun + TypeScript**, `Bun.serve`, `bun:sqlite`, `Bun.password`, `Bun.CryptoHasher`, `Bun.spawn`, `Bun.sleep`, `bun test` |
| 2 | Banco | **SQLite** (WAL), uma escrita por vez, camada de repositório para trocar por Postgres depois |
| 3 | Onde cada rotina roda | **Híbrido por rotina**: `phone`, `server` ou `auto` |
| 4 | Trabalho pesado | **Container separado** (`agent-host`), sem porta pública |
| 5 | Push | **FCM**, opcional, só como campainha (sem conteúdo) |
| 6 | Duas pessoas agora | **Contas isoladas**; nada compartilhado até o sistema de casa existir |
| 7 | Deploy | **Dokploy** (Docker + Traefik/TLS); só o `agent-server` vê a internet |
| 8 | Código | `server-personal/` neste repo, MIT, quando a implementação começar (a árvore `server/` é do serviço da casa, spec família) |

## 2. O que o serviço é (e o que não é)

É uma API + worker sempre ligado, com três papéis:

1. **Sincronização** — o serviço que o app já espera (`Handoff.kt`/`Handoffs.kt`), agora disponível 24h.
2. **Braços e relógio** — agenda confiável, webhooks, monitores, jobs pesados, arquivos e páginas.
3. **Campainha** — avisa o telefone quando há resultado novo (FCM), sem carregar dado pessoal.

Não é: um cérebro substituto do celular, um cofre de senhas em texto claro, um proxy aberto, nem um serviço
multi-inquilino para dezenas de pessoas.

## 3. Arquitetura

```
celular (cérebro pessoal, agent.db)
   │  WSS/TLS de saída + long-poll (sem porta de entrada no celular)
   ▼
agent-server (Bun, pública na 443) ── SQLite (/data)
   │        │
   │        ├── agendador + fila + webhooks + monitores
   │        └── FCM (campainha, opcional)
   ▼
agent-host (container interno, sem porta) ── jobs, Playwright, ffmpeg
```

- **Só o `agent-server` é exposto.** O `agent-host` e o navegador headless ficam na rede interna do compose.
- **O celular sempre inicia a conexão.** Nenhuma porta aberta no telefone, funciona atrás de CGNAT.
- **Autoridade por dado.** O `agent.db` do celular é do cérebro pessoal; o servidor guarda o que é dele (fila,
  agenda, webhooks, arquivos, resultados). Nada de replicação bidirecional.
- **O serviço não lê o `agent.db`.** Só recebe o que o app envia e devolve o que o app pede.

## 4. Modelo de dados (SQLite)

Tudo com `user_id` e índice por usuário. Retenção entre parênteses.

| Tabela | Campos principais | Notas |
|---|---|---|
| `users` | id, email, password_hash (argon2id), created_at, disabled_at | 2 contas no máximo por padrão |
| `devices` | id, user_id, name, kind, token_hash, push_token, created_at, last_seen_at, revoked_at | token opaco, só o hash |
| `sync_changes` | seq, user_id, entity, entity_id, deleted, stamp, payload, created_at | cursor do app; 30 dias |
| `jobs` | id, user_id, kind, status, payload, result, error, attempts, idempotency_key, timestamps | queued/running/succeeded/failed/cancelled; 90 dias |
| `schedules` | id, user_id, routine_id, name, when_json, location, payload, enabled, next_run_at, last_run_at | espelho da rotina |
| `schedule_runs` | id, schedule_id, slot, status, job_id, error | único (schedule_id, slot) — idempotência do alarme |
| `webhooks` | id, user_id, name, secret_cipher, event_type, filters_json, enabled | segredo nunca volta |
| `webhook_receipts` | id, webhook_id, delivery_id, received_at, status, reason | único (webhook_id, delivery_id); 7 dias |
| `files` | id, user_id, name, size, sha256, path, created_at | um diretório por arquivo |
| `usage` | id, user_id, kind, amount, meta, at | 24 meses |
| `audit` | id, user_id, action, target, at, ip | 400 dias |

Índices mínimos: `sync_changes(user_id, seq)`, `jobs(user_id, status, created_at)`,
`schedule_runs(schedule_id, slot)`, `webhook_receipts(webhook_id, delivery_id)`.
`PRAGMA journal_mode=WAL`, `busy_timeout=5000`, `foreign_keys=ON`.

## 5. Protocolo

### Fase A — sem mexer no app

O app já fala:

```
POST /v1/auth/register | /v1/auth/login   {email,password} -> {token}
GET  /v1/devices                          -> lista
POST /v1/devices/revoke
POST /v1/sync/push                        {device, changes:[{entity,id,deleted,stamp,payload}]}
GET  /v1/sync/pull?since=&entity=&wait=   -> {changes, cursor}
POST /v1/notify
```

O servidor produz **resultados**, no formato que o app já entende: um job que termina vira uma mudança
`entity=handoff` com `{jobId, ref, title, state, result, host, endedAt}`. Webhooks e monitores rodam 24h; o
resultado aparece no app quando ele abre. **Nenhuma mudança no APK.**

### Fase B — com mudança no app

Para o servidor mandar **comando** ao celular:

- entidade `command`: `{commandId, routineId, prompt, dueAt, payload, expiresAt}`;
- o app puxa `entity=command`, executa na sua própria engine e devolve `POST /v1/commands/{id}/ack`
  ou uma mudança `command_result`;
- FCM (data-only, `{type:"sync"}`) só acorda o app para puxar.

Regras: comando tem prazo; se o celular não confirmar, o servidor marca `expired` e decide pela política da
rotina (ver §6). Nada de comando sem `commandId` — reenvio devolve o mesmo estado.

## 6. Rotinas híbridas

Cada rotina ganha `location`:

| Valor | Onde roda | Quando usar |
|---|---|---|
| `phone` | no celular | precisa de sensores, apps, câmera, localização, notificações locais |
| `server` | no servidor | precisa de URL pública, rodar com o celular desligado, trabalho pesado |
| `auto` | celular se esteve online há < 60 s; senão servidor | rotina que pode rodar em qualquer lugar |

- **Agenda confiável**: o agendador do servidor acorda a cada 30 s, calcula o próximo slot e grava
  `schedule_runs(slot)` antes de executar — igual ao `RunLedger` do app. Slot perdido por queda não roda duas
  vezes; o atraso é registrado e o run roda uma vez com o aviso de atraso.
- **Edição**: a rotina vive no app. Ao marcar `server`/`auto`, o app envia a definição (nome, prompt, agenda,
  payload) e o servidor guarda o espelho. Editar no app reenvia; apagar no app apaga no servidor.
- **Resultado**: job terminado → mudança `handoff` (Fase A) ou `command_result` (Fase B). O app mostra como
  resultado de rotina, com o mesmo visual de hoje.
- **Modelo no servidor**: rotinas `server` que precisam de julgamento rodam um turno no `agent-host` com uma
  **chave de provedor só do servidor** (arquivo 0600, fora do banco e do backup), com limite de gasto. Rotinas
  que são só script/HTTP não precisam de chave. Sem chave, o servidor recusa rotina `server` que exige modelo e
  diz por quê.

## 7. Webhooks

- `POST /v1/webhooks` cria endpoint + segredo; o segredo aparece **uma vez** e fica cifrado no banco.
- Formato Standard Webhooks: `sha256=HMAC(timestamp.deliveryId.body)`, janela de 5 min, `webhook-id`
  idempotente por 7 dias, corpo ≤512 KiB, `202` para aceito, `200` para duplicado.
- Filtros por tipo de evento e JSON Pointer (máx. 128), iguais aos do OpenBot (referência de desenho).
- O corpo entra no job como **dado**, nunca como instrução; acima de 60k chars vira arquivo + prévia.
- Retry com backoff para `5xx` do destino; desabilitar/rotacionar segredo a qualquer momento.
- Uso típico: GitHub, Stripe, formulário, IFTTT/Zapier, e-mail encaminhado.

## 8. Monitores (watchers) no servidor

- Mesmo contrato do `Watchers.kt`: script ESM, estado em `WATCH_STATE`, última linha do stdout
  `{"fire":bool,"message":"...","state":{}}`; **sem chamada de modelo**.
- Roda a cada N minutos no servidor; o estado persiste por monitor.
- Quando `fire`, vira job: notificação/handoff, ou turno de agente se a rotina pedir.
- Navegador headless (Playwright) opcional para sites que exigem JS; o script recebe `page` e as mesmas ações
  do app (goto, click, type, waitFor, text).
- Vantagem sobre o celular: sem Doze, sem bateria, estado grande, rede estável. É o lugar natural para preço,
  disponibilidade e "mudou algo nessa página".

## 9. Jobs e `agent-host`

| Tipo | O que faz | Limite |
|---|---|---|
| `script` | Bun/Node sandbox | 60 s, 256 MB, rede allowlist |
| `http` | requisição + validação | 30 s, 10 MB |
| `browser` | Playwright headless | 120 s, 1 GB, 1 contexto |
| `agent` | turno de agente (Claude/Codex/etc.) | 15 min, cota por dia |
| `transcode` | ffmpeg/áudio/vídeo | 10 min, 2 GB |

- `Bun.spawn` com env allowlist, timeout e kill da árvore de processos.
- Sem porta pública; o `agent-server` fala com o `agent-host` pela rede interna.
- Arquivos: `/data/files/<user>/<id>/<nome>`, sha256 verificado na leitura, 500 MB por arquivo, 5 GB por usuário.
- Todo job tem `idempotency_key`; reenvio devolve o job existente.

## 10. Push (FCM)

- Opcional. Sem configuração, o serviço funciona e o app vê o resultado ao abrir.
- Mensagem **data-only** `{type:"sync"}`; nenhum texto, nome ou conteúdo.
- Registro: `POST /v1/devices` aceita `push_token`; renovação e remoção no mesmo endpoint.
- Requisitos: projeto Firebase, `google-services.json` no build do app (Fase B) e conta de serviço no servidor.
- **Relação com o spec da família**: o D11 daquele spec decidiu *sem push* para o chat da casa e alarme local
  para lembretes. Aqui o FCM é só para eventos do serviço pessoal (webhook/job). O D11 não muda; se um dia a
  casa quiser usar o mesmo canal, é uma decisão nova e explícita.

## 11. Segurança

- TLS só (Traefik/Let's Encrypt); nada de HTTP público.
- Tokens opacos (32 bytes), só hash no banco, comparação em tempo constante; revogação por dispositivo.
- Senha com argon2id (`Bun.password`); limite de tentativas por IP+e-mail.
- Registro fechado depois da primeira conta; a segunda pessoa entra por convite de uso único (10 min).
- Segredos em arquivo 0600 ou env, nunca no banco nem no backup; log com máscara.
- Webhooks e jobs: allowlist de rede, bloqueio de IP privado/loopback (SSRF), limite de corpo e de taxa.
- Auditoria de login, revogação, criação/rotação de webhook, execução de job.
- Backup diário cifrado (idade/GPG) para fora da VPS; testar restauração uma vez por mês.

## 12. Deploy no Dokploy

1. Projeto → Environment → **Compose** apontando para `server-personal/docker-compose.yml` (quando existir).
2. Serviço `agent-server`: domínio `agent.seudominio.com` → porta interna `8080`, HTTPS ligado.
3. Volume `agent-data` em `/data`; `agent-host` sem domínio, sem porta publicada.
4. Env: `PUBLIC_URL`, `JWT_SECRET`, `DATA_DIR=/data`, `ALLOW_REGISTRATION`, `SIGNUP_TOKEN`, `FCM_*` (opcional).
5. Deploy; healthcheck `GET /health`.
6. Primeiro acesso: criar conta, parear o celular, depois **fechar o registro** (`ALLOW_REGISTRATION=0`).

Migrações rodam no boot, com lock e `schema_version`; antes de migrar, backup automático do `data.db`.
Rollback = imagem anterior + backup.

## 13. Backups, retenção e observabilidade

- Backup diário 14 dias + semanal 8 semanas, cifrado, fora da VPS.
- Retenção: sync 30 d, jobs 90 d, receipts 7 d, audit 400 d, usage 24 meses.
- Logs JSON por requisição/job (com mascaramento); `/metrics` para Prometheus (jobs, fila, latência, erros).
- Um endpoint `/v1/status` para o app mostrar "servidor ok / fila / último job".

## 14. Fases e critério de aceite

| Fase | Entrega | Aceite |
|---|---|---|
| F1 | auth, devices, sync, fila | app pareia, empurra e puxa; teste de restart sem perder mudança |
| F2 | agendador + jobs + handoff | rotina `server` roda com o celular desligado e o resultado aparece ao abrir |
| F3 | webhooks | um POST assinado cria job; duplicado não roda duas vezes; segredo não aparece em log |
| F4 | monitores + Playwright | monitor de preço dispara uma vez, com estado persistido |
| F5 | FCM + comandos (Fase B) | celular acorda e executa rotina `phone`; comando expirado não roda |
| F6 | arquivos, páginas, e-mail, cofre | um por vez, cada um com spec curta própria |

## 15. Relação com o spec da família

- **Não duplicar**: `fam.*`, `household.db`, papéis, convite por `pass`, ledger e finanças são daquele spec.
- **Dois cérebros**: o cérebro pessoal continua no celular; o da casa, no serviço da casa. Este spec é o
  primeiro; não toca no segundo.
- **Mesma VPS, serviços separados**: podem compartilhar máquina e TLS, não tabelas.
- **Push**: FCM aqui é só do serviço pessoal; o D11 (sem push no chat da casa) permanece.
- **Schema do app**: o spec da família prevê v9→v10/v10→v11. Este spec não cria tabela no app na Fase A;
  na Fase B, a tabela de comandos entra na migração seguinte, sem `fallbackToDestructiveMigration`.

## 16. O que fica em aberto (um ponto só)

Rotinas `server` que precisam de julgamento usam uma **chave de provedor no servidor** (decisão proposta,
com limite de gasto). A alternativa é o servidor só rodar script/HTTP e nunca chamar modelo — mais barato e
mais seguro, porém webhooks e monitores não conseguem "pensar" sozinhos.

Recomendação: permitir `agent` jobs com uma chave dedicada e limite diário; sem a chave, o servidor continua
útil para script/HTTP. Se você preferir o modo restrito, é só dizer — muda uma linha da spec, não a arquitetura.
