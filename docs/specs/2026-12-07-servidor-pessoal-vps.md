# Servidor pessoal na VPS — spec

> Status: proposta fechada para revisão. Nada implementado.
> Escopo: o serviço que roda na **sua** VPS para dar ao app o que o celular não consegue: estar sempre ligado,
> ter URL pública, rodar trabalho pesado e acordar o telefone.
> Fora de escopo: o sistema de casa/família. Esse já tem spec próprio
> (`docs/specs/2026-11-28-familia-e-contador-design.md`) e **não** é duplicado aqui.
> **Revisão 2 (2026-12-15):** incorpora o contrato de implementação das 10 capacidades de presença e servidor pessoal
> (identidade postal, biblioteca/arquivista, guardião de recibos/assinaturas, navegador remoto com takeover, hub
> OAuth/MCP, sentinelas de tópico, briefing de reuniões, salas de projeto, política/aprovações/freio e cofre de ação)
> nas fases **F7–F12**, com tabelas novas (§4.1), endpoints e aceite (§17). O escopo do app correspondente está em
> `docs/specs/2026-12-07-capacidades-do-agente-design.md` §6.1.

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
| 9 | Política e aprovações | Motor no `agent-server` fora do modelo; padrão negar; aprovação assinada de uso único com prazo; kill switch global/por agente/rotina; regras nascem no app e são espelhadas |
| 10 | Identidade postal | Subdomínio dedicado com SPF/DKIM/DMARC; aliases; só dono verificado instrui; terceiro é dado; ingresso por adaptador de provedor (webhook HMAC) ou MTA isolado; saída por relay; nunca MTA aberto no `agent-server` |
| 11 | Biblioteca e índice | Arquivos em `/data/files`, metadados/índice em SQLite (FTS5 + vetor em BLOB); OCR/transcrição em job; cifra para conteúdo sensível; retenção/expurgo por origem |
| 12 | Navegador remoto | Chromium persistente no `agent-host` sem porta pública; perfis/cookies cifrados por site; stream/takeover via WSS pelo `agent-server`; allowlist SSRF; esquecer revoga |
| 13 | Hub OAuth/MCP | Callbacks OAuth na 443; tokens cifrados; endpoint MCP autenticado por token de cliente com escopo e auditoria; leitura de dados do app via fila quando offline |
| 14 | Cofre de ação | Segredo cifrado no cliente; formulário privado/TOTP gerado no celular; entrega efêmera ao navegador; cartão de uso único só com emissor parceiro; nunca em log/transcript |
| 15 | Dono dos dados novos | Tabelas novas são do servidor; app recebe/consulta via sync, handoff/comando; sem leitura de `household.db` e sem replicação bidirecional (D11/D27 do guarda-chuva) |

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

### 4.1 Tabelas da revisão 2 (F7–F12)

Todas com `user_id`/`id` e índice por dono; retenção entre parênteses. Nenhuma é lida pelo serviço da casa.

| Tabela | Campos principais | Notas |
|---|---|---|
| `policies` | id, user_id, scope_kind (global/agent/routine/tool), scope_id, rule_json, version, updated_at | Espelho das regras do app; o servidor aplica (§17.1) |
| `approvals` | id, user_id, kind, action_json, action_hash, status (pending/approved/denied/expired), created_at, expires_at, decided_at, decided_via, decided_by_device, token_hash | Token de link de uso único; nunca guarda segredo; (400 d) |
| `user_flags` | user_id, key, value_json, updated_at | `paused`, estado leve de controle |
| `mail_identities` | id, user_id, address, display_name, daily_limit, enabled, created_at | Endereço principal do agente |
| `mail_owners` | id, identity_id, address, verified_at | Só estes endereços instruem; verificação por código |
| `mail_aliases` | id, identity_id, alias, context, enabled | Contexto por alias |
| `mail_threads` | id, user_id, identity_id, subject, counterparties_json, state, related_task_id, created_at, updated_at | Thread com o agente |
| `mail_messages` | id, user_id, thread_id, direction, from_addr, to_json, cc_json, subject, body_text, raw_file_id, message_id, in_reply_to, origin, external_data, status, created_at | Único (user_id, message_id); 180 d |
| `browser_sessions` | id, user_id, site, storage_cipher, cookie_cipher, allowlist_json, created_at, last_used_at, expires_at, revoked_at | Sessão cifrada; sem porta pública |
| `library_items` | id, user_id, file_id, title, kind, source, source_ref, metadata_json, retention, created_at, deleted_at | Referencia `files`; até apagar |
| `library_chunks` | id, item_id, ord, text, token_count, embedding BLOB, model, dim | FTS5 + busca vetorial |
| `watch_topics` | id, user_id, name, sources_json, schedule_json, filters_json, state_json, budget_json, enabled, last_checked_at, next_check_at | Estado da sentinela |
| `watch_evidence` | id, topic_id, source_url, captured_at, sha256, snapshot_file_id, changed, summary, dedupe_key | Único (topic_id, dedupe_key); 90 d |
| `receipts` | id, user_id, source_mail_id, source_file_id, vendor, amount_cents, currency, issued_at, due_at, renewal_at, category, confidence, status, raw_json | Extração com fonte; 24 m |
| `subscriptions` | id, user_id, vendor, name, amount_cents, currency, period, renewal_at, trial_ends_at, status, source_receipt_id, price_history_json | Ledger do servidor; 24 m |
| `obligations` | id, user_id, title, due_at, recurrence, source_ref, status, snoozed_until | Vencimentos/obrigações; 24 m |
| `rooms` | id, user_id, name, goal, status, budget_json, created_at, closed_at | Sala de projeto |
| `room_agents` | id, room_id, name, role, instructions, model, memory_scope, status, created_at | Teto 3–4 por sala |
| `room_tasks` | id, room_id, title, description, owner_agent_id, status, parent_id, created_at, ended_at | Dono único por tarefa |
| `room_messages` | id, room_id, sender_kind, sender_id, body, attachments_json, created_at | Canal da sala; 90 d |
| `meetings` | id, user_id, calendar_event_id, title, starts_at, brief_json, status, created_at | Briefing |
| `meeting_media` | id, meeting_id, user_id, file_id, kind, language, status, transcript_text_path, segments_json, retention_until, consent_at | Retenção 30 d configurável |
| `connections` | id, user_id, provider, account_label, scopes_json, token_cipher, status, last_refresh_at, created_at, updated_at | OAuth/MCP de saída |
| `mcp_clients` | id, user_id, name, token_hash, scopes_json, created_at, last_seen_at, revoked_at | Clientes MCP de entrada |
| `mcp_requests` | id, user_id, client_id, tool, args_json, status, result_json, expires_at, created_at | Correlação de pedidos externos; 30 d |
| `vault_items` | id, user_id, kind, label, ciphertext, nonce, meta_json, created_at, updated_at | Cifrado no cliente; até revogar |

Índices adicionais: `mail_messages(user_id, thread_id, created_at)` e único `(user_id, message_id)`;
`mail_owners(identity_id, address)` único; `approvals(user_id, status, expires_at)` e único `token_hash`;
`library_items(user_id, deleted_at)`,
`library_chunks(item_id, ord)`; `watch_topics(user_id, enabled, next_check_at)`, `watch_evidence(topic_id, captured_at)`;
`receipts(user_id, vendor, issued_at)`, `subscriptions(user_id, status, renewal_at)`, `obligations(user_id, status, due_at)`;
`rooms(user_id, status)`, `room_tasks(room_id, status)`, `room_messages(room_id, created_at)`;
`meetings(user_id, starts_at)`, `meeting_media(meeting_id)`; `connections(user_id, provider)`,
`mcp_clients(token_hash)` único, `mcp_requests(client_id, status)`, `vault_items(user_id, kind)`.
Busca da biblioteca: tabela virtual FTS5 sobre `library_chunks.text` + distância de cosseno dos vetores em BLOB
(calculada em código; sem dependência externa).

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

### Fase C — protocolo das capacidades de presença (F7–F12)

Mesmo contrato de autenticação por dispositivo (Bearer token opaco, hash no banco), JSON, idempotência e auditoria;
só o `agent-server` fala com o celular e com o `agent-host`. Resumo das rotas (detalhe e aceite no §17):

- **Controle:** `GET/PUT /v1/policies`, `GET /v1/approvals`, `POST /v1/approvals/{id}/respond`,
  `POST /v1/approvals/{id}/decision?token=` (link assinado), `POST /v1/control/pause|resume`,
  `GET /v1/activity`.
- **E-mail:** `POST /v1/mail/inbound` (HMAC do adaptador), `GET /v1/mail/identities`, `PUT /v1/mail/identity`,
  `GET /v1/mail/threads`, `GET /v1/mail/threads/{id}`, `POST /v1/mail/drafts`, `POST /v1/mail/send`.
- **Biblioteca:** `POST /v1/library/items` (multipart ou file_id), `GET /v1/library/items?q=`,
  `GET/DELETE /v1/library/items/{id}`, `POST /v1/library/items/{id}/share`, `GET /v1/library/items/{id}/content`.
- **Sentinelas:** CRUD `/v1/watch-topics`, `POST /v1/watch-topics/{id}/pause|resume`,
  `GET /v1/watch-topics/{id}/evidence`.
- **Guardião:** `GET /v1/receipts`, `GET /v1/subscriptions`, `PATCH /v1/subscriptions/{id}`,
  `GET /v1/obligations`, `POST /v1/obligations/{id}/ack|snooze`.
- **Navegador remoto:** CRUD `/v1/browser/sessions`, `DELETE /v1/browser/sessions/{id}`,
  `WSS /v1/browser/sessions/{id}/stream` (frames/mouse/teclado; takeover autenticado),
  `POST /v1/browser/sessions/{id}/takeover` e `/release`; input só com grant de takeover ativo.
- **Hub OAuth/MCP:** `POST /v1/oauth/{provider}/start`, `GET /v1/oauth/{provider}/callback`,
  `GET/DELETE /v1/connections`, `GET /v1/mcp/clients`, `POST /v1/mcp/clients`, `DELETE /v1/mcp/clients/{id}`,
  `POST /v1/mcp` (Streamable HTTP MCP, token de cliente com escopo).
- **Salas:** CRUD `/v1/rooms`, `POST /v1/rooms/{id}/agents`, `POST /v1/rooms/{id}/messages`,
  `POST /v1/rooms/{id}/tasks`, `POST /v1/rooms/{id}/pause|resume|cancel`.
- **Reuniões:** `GET/POST /v1/meetings`, `GET /v1/meetings/{id}`, `POST /v1/meetings/{id}/notes` (upload de áudio/notas),
  `GET /v1/meetings/{id}/transcript`, `DELETE /v1/meetings/{id}/transcript`.
- **Cofre de ação:** `GET /v1/vault/items` (metadados), `PUT/DELETE /v1/vault/items/{id}` (cifra do cliente),
  `POST /v1/vault/fill` (pedido de preenchimento efêmero), `POST /v1/vault/payment-request` (se houver emissor).

Entidades novas no sync (quando o app precisa ver estado do servidor): `email_thread`, `library_item`,
`watch_evidence`, `receipt`, `subscription`, `obligation`, `room_summary`, `meeting_summary`, `approval`,
`browser_session_summary`, `server_health`. Escritas do app continuam via handoff/comando; servidor não escreve no
`agent.db` (D11/D27).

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
- **Gate de política (F7)**: antes de executar qualquer job, comando, webhook, saída de e-mail, compra ou turno de
  agente, o servidor consulta `policies`/`approvals`; ação que exige aprovação vira `pending` com prazo e padrão
  negar. O gate fica fora do prompt/modelo e vale também para rotinas `auto` e `server` (§17.1).

## 7. Webhooks

- `POST /v1/webhooks` cria endpoint + segredo; o segredo aparece **uma vez** e fica cifrado no banco.
- Formato Standard Webhooks: `sha256=HMAC(timestamp.deliveryId.body)`, janela de 5 min, `webhook-id`
  idempotente por 7 dias, corpo ≤512 KiB, `202` para aceito, `200` para duplicado.
- Filtros por tipo de evento e JSON Pointer (máx. 128), iguais aos do OpenBot (referência de desenho).
- O corpo entra no job como **dado**, nunca como instrução; acima de 60k chars vira arquivo + prévia.
- Retry com backoff para `5xx` do destino; desabilitar/rotacionar segredo a qualquer momento.
- Uso típico: GitHub, Stripe, formulário, IFTTT/Zapier, e-mail encaminhado.
- **Ingresso de e-mail (F8):** o adaptador de e-mail entrega a mensagem crua em `POST /v1/mail/inbound` com HMAC
  próprio (`MAIL_INBOUND_SECRET`), janela curta e dedupe por `message_id`; o agente-server não abre porta SMTP.
  OAuth callbacks (`/v1/oauth/{provider}/callback`) também usam a 443 com `state` assinado e de uso único.

## 8. Monitores (watchers) no servidor

- Mesmo contrato do `Watchers.kt`: script ESM, estado em `WATCH_STATE`, última linha do stdout
  `{"fire":bool,"message":"...","state":{}}`; **sem chamada de modelo**.
- Roda a cada N minutos no servidor; o estado persiste por monitor.
- Quando `fire`, vira job: notificação/handoff, ou turno de agente se a rotina pedir.
- Navegador headless (Playwright) opcional para sites que exigem JS; o script recebe `page` e as mesmas ações
  do app (goto, click, type, waitFor, text).
- Vantagem sobre o celular: sem Doze, sem bateria, estado grande, rede estável. É o lugar natural para preço,
  disponibilidade e "mudou algo nessa página".
- **Sentinelas de tópico (F10):** usam o mesmo runner/estado, mas com múltiplas fontes, snapshots em
  `/data/files`, evidência em `watch_evidence`, dedupe por hash e diff semântico; o job `agent` só roda quando há
  mudança relevante (`fire`) e dentro do orçamento da sentinela (§17.7).

## 9. Jobs e `agent-host`

| Tipo | O que faz | Limite |
|---|---|---|
| `script` | Bun/Node sandbox | 60 s, 256 MB, rede allowlist |
| `http` | requisição + validação | 30 s, 10 MB |
| `browser` | Playwright headless (pode anexar `browser_session`) | 120 s, 1 GB, 1 contexto |
| `agent` | turno de agente (Claude/Codex/etc.) | 15 min, cota por dia |
| `transcode` | ffmpeg/áudio/vídeo | 10 min, 2 GB |
| `ocr` | OCR/extração de PDF, imagem e recibos | 2 min, 512 MB |
| `transcribe` | ffmpeg + Whisper/legenda | 15 min, 2 GB |
| `index` | chunk + FTS/embedding da biblioteca | 5 min, 512 MB |

- `Bun.spawn` com env allowlist, timeout e kill da árvore de processos.
- Sem porta pública; o `agent-server` fala com o `agent-host` pela rede interna.
- Arquivos: `/data/files/<user>/<id>/<nome>`, sha256 verificado na leitura, 500 MB por arquivo, 5 GB por usuário.
- Todo job tem `idempotency_key`; reenvio devolve o job existente.
- Jobs novos da revisão 2: `ocr`/`index` alimentam a biblioteca (F8), `transcribe` atende reuniões (F10), `browser`
  com `browser_session` atende sessões persistentes (F9). Saída de job pode virar `handoff`, item de biblioteca ou
  linha em `meeting_media`, nunca escrita direta no `agent.db`.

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
- **Revisão 2 — e-mail:** SPF/DKIM/DMARC no subdomínio; ingress HMAC; só dono verificado instrui; terceiro é dado;
  limite de envio; sem relay aberto; corpo/assunto com máscara nos logs.
- **Revisão 2 — sessões de navegador:** cifra por site, TTL de inatividade, revogação por sessão, host sem porta
  pública, input só com grant de takeover, gravação de tela sob demanda e auditada.
- **Revisão 2 — segredos do cofre:** cifra no cliente; entrega efêmera ao `agent-host` sem persistência/log; TOTP
  gerado no celular; cartão de uso único só com emissor parceiro; teste de restore do cofre.
- **Revisão 2 — OAuth/MCP:** `state` assinado e de uso único; token de cliente com hash e escopo mínimo; allowlist
  de ferramentas MCP; nada de ferramenta de sistema/cofre; rate limit por cliente; auditoria de cada chamada.
- **Revisão 2 — política:** motor fora do modelo; padrão negar; prazo e uso único da aprovação; kill switch
  auditado; teste de que prompt/conteúdo externo não altera a regra.
- **Revisão 2 — biblioteca/reuniões/recibos:** cifra em repouso para sensível, retenção curta configurável,
  consentimento de gravação, redação antes do modelo, expurgo de derivados (índice/OCR) ao apagar.
- **Revisão 2 — salas:** teto 3–4 agentes, orçamento/tempo máximos, workspace isolado por sala, kill switch
  por sala, agente não altera o próprio escopo.

## 12. Deploy no Dokploy

1. Projeto → Environment → **Compose** apontando para `server-personal/docker-compose.yml` (quando existir).
2. Serviço `agent-server`: domínio `agent.seudominio.com` → porta interna `8080`, HTTPS ligado.
3. Volume `agent-data` em `/data`; `agent-host` sem domínio, sem porta publicada.
4. Env: `PUBLIC_URL`, `JWT_SECRET`, `DATA_DIR=/data`, `ALLOW_REGISTRATION`, `SIGNUP_TOKEN`, `FCM_*` (opcional);
   revisão 2: `MAIL_DOMAIN`, `MAIL_INBOUND_SECRET`, `MAIL_EGRESS_*` (relay), `APPROVAL_HMAC_KEY`,
   `OAUTH_CLIENT_*`/`OAUTH_REDIRECT_BASE`, `MCP_BASE_URL`, `WHISPER_*` (ou vazio = local no host), `EMBEDDING_*`
   (ou vazio = local), `BROWSER_MAX_SESSIONS`, `GENERIC_SECRET_KEY`/chaves de cifra em arquivo 0600.
5. Deploy; healthcheck `GET /health`.
6. Primeiro acesso: criar conta, parear o celular, depois **fechar o registro** (`ALLOW_REGISTRATION=0`).

Migrações rodam no boot, com lock e `schema_version`; antes de migrar, backup automático do `data.db`.
Rollback = imagem anterior + backup. Subdomínio de e-mail (MX/SPF/DKIM/DMARC) e OAuth redirect URI são configurados
fora do compose; nada de segredo de e-mail/OAuth no APK.

## 13. Backups, retenção e observabilidade

- Backup diário 14 dias + semanal 8 semanas, cifrado, fora da VPS.
- Retenção: sync 30 d, jobs 90 d, receipts 7 d (webhook), audit 400 d, usage 24 meses; revisão 2: mail 180 d,
  watch_evidence 90 d, recibos/assinaturas/obrigações 24 m, meeting_media 30 d (configurável), room_messages 90 d,
  mcp_requests 30 d, approvals 400 d, biblioteca/vault até apagar/revogar.
- Logs JSON por requisição/job (com mascaramento); `/metrics` para Prometheus (jobs, fila, latência, erros);
  revisão 2: sessões de navegador ativas, sentinelas e falhas, itens indexados, aprovações pendentes/expiradas,
  envios de e-mail, custo por sala/sentinela, tempo de takeover e falhas de OAuth/MCP.
- Um endpoint `/v1/status` para o app mostrar "servidor ok / fila / último job" + saúde de mail/browser/índice.

## 14. Fases e critério de aceite

| Fase | Entrega | Aceite |
|---|---|---|
| F1 | auth, devices, sync, fila | app pareia, empurra e puxa; teste de restart sem perder mudança |
| F2 | agendador + jobs + handoff | rotina `server` roda com o celular desligado e o resultado aparece ao abrir |
| F3 | webhooks | um POST assinado cria job; duplicado não roda duas vezes; segredo não aparece em log |
| F4 | monitores + Playwright | monitor de preço dispara uma vez, com estado persistido |
| F5 | FCM + comandos (Fase B) | celular acorda e executa rotina `phone`; comando expirado não roda |
| F6 | arquivos, páginas, e-mail, cofre | um por vez, cada um com spec curta própria (fundação de F8–F12) |
| **F7** | política, aprovações assíncronas e freio de mão (§17.1) | prompt/modelo não fura regra; aprovação expirada nega; link de uso único; kill switch para fila/jobs/monitores/saída; auditoria e relatório |
| **F8** | identidade postal + biblioteca indexada + guardião de recibos/assinaturas/obrigações (§17.2–17.4) | alias recebe e responde com aprovação; recibo vira renovação/obrigação com fonte; OCR/busca híbrida; expurgo de derivados |
| **F9** | navegador remoto persistente + hub OAuth/MCP (§17.5–17.6) | sessão cifrada sobrevive a restart; takeover pelo celular funciona; OAuth conclui na 443; MCP externo lê/escrita vira aprovação; revogação em <1 min |
| **F10** | sentinelas de tópico + briefing/pós-briefing de reuniões (§17.7–17.8) | sentinela só acorda com mudança relevante e mostra evidência; áudio vira transcrição/ata/decisões; tarefas sugeridas, não silenciosas; sem bot em chamada |
| **F11** | salas de projeto persistentes (§17.9) | sala com 3–4 agentes, workspace/canal, dono único de tarefa, revisão, orçamento e pausa; especialista não fala direto com o usuário |
| **F12** | cofre de ação (formulário privado, TOTP, cartão de uso único) (§17.10) | segredo nunca aparece em log/prompt/transcript; primeiro uso por origem; compra com teto e aprovação; restore do cofre testado |

Ordem recomendada: **F1 → F2 → F7 → F3 → F4 → F8 → F9 → F10 → F11 → F12**, com F5/F6 conforme necessidade. F7 vem
antes de qualquer ação externa desassistida; F12 é o maior risco e não é pré-requisito de nada.

## 15. Relação com o spec da família

- **Não duplicar**: `fam.*`, `household.db`, papéis, convite por `pass`, ledger e finanças são daquele spec.
- **Dois cérebros**: o cérebro pessoal continua no celular; o da casa, no serviço da casa. Este spec é o
  primeiro; não toca no segundo.
- **Mesma VPS, serviços separados**: podem compartilhar máquina e TLS, não tabelas.
- **Push**: FCM aqui é só do serviço pessoal; o D11 (sem push no chat da casa) permanece.
- **Schema do app**: o spec da família prevê v9→v10/v10→v11. Este spec não cria tabela no app na Fase A;
  na Fase B, a tabela de comandos entra na migração seguinte, sem `fallbackToDestructiveMigration`.
- **Revisão 2**: e-mail/biblioteca/cofre/recibos/salas/reuniões são do serviço pessoal e nunca leem `household.db`;
  o domínio de e-mail é subdomínio pessoal, separado do serviço da casa.

## 16. Chave de modelo no servidor (resolvido pelo guarda-chuva)

Rotinas `server` que precisam de julgamento usam uma **chave de provedor só do servidor** (arquivo 0600, fora do
banco e do backup), com limite diário de gasto — decisão D19 do documento guarda-chuva. Sem a chave, o servidor
continua útil para script/HTTP e recusa rotina `server` que exige modelo explicando o motivo.

## 17. Contratos das capacidades novas (revisão 2)

Tudo abaixo roda no `agent-server`/`agent-host`, atrás da auth de dispositivo existente, com `idempotency_key`
quando houver efeito colateral, auditoria em `audit` e nenhum segredo em log. O escopo de tools/telas do app está
em `docs/specs/2026-12-07-capacidades-do-agente-design.md` §6.1.

### 17.1 Política, aprovações e freio de mão (F7)

- **Tabelas:** `policies`, `approvals`, `user_flags`; custo/limites usam `usage`; trilha em `audit`.
- **Regra mínima (`rule_json`):** `{tool, action, decision: "allow"|"ask"|"deny", limits: {money_cents, tokens,
  messages, jobs_per_day}, quiet_hours, approval_ttl_s, on_timeout: "deny"|"cancel"}`; escopos `global`, `agent`,
  `routine`, `tool`. O app envia a versão espelhada (`PUT /v1/policies` com `version`); o servidor rejeita versão
  antiga e aplica o gate a job, comando, webhook, saída de e-mail, compra, turno de agente e chamada MCP de escrita.
  Ação desconhecida ou com efeito externo sem regra = `ask` (padrão negar).
- **Aprovação:** `POST /v1/approvals` cria `pending` com `action_json` + `action_hash` + `expires_at`; FCM só toca a
  campainha; o app responde por card ou por link assinado de uso único (`HMAC(APPROVAL_HMAC_KEY, id|hash|exp|nonce)`,
  `token_hash` no banco, página mínima em `/a/{token}`). Decisão é atômica `pending → approved|denied|expired`; o
  hash amarra a aprovação à ação exata (trocar valor/destinatário invalida). Aprovado gera grant de uso único para o
  job; expirado/negado nunca executa. Aprovação não guarda segredo.
- **Auto-review:** antes de saída externa (e-mail, mensagem, webhook de volta, link compartilhado) um classificador
  separado do modelo principal — chave/limite próprios (D19) — checa conteúdo, destinatários e dados sensíveis;
  falha do classificador = `ask`/negar, nunca `allow`. Regras nunca podem desligar o classificador nem o gate.
- **Freio de mão:** `POST /v1/control/pause` com escopo `global|agent|routine|job` grava `user_flags.paused`;
  scheduler, fila, workers e browser checam no início e entre passos; job em curso recebe cancelamento/kill tree;
  `resume` audita. O servidor expõe `/v1/activity` (ações, custos, saídas, negações) e gera o resumo semanal.
- **Aceite:** teste de bypass por prompt/conteúdo externo falha em bloquear; aprovação expirada/negada não executa;
  link só funciona uma vez; pausa para fila/jobs/monitores/saída em <5 s; toda ação e custo aparecem no relatório.

### 17.2 Identidade postal e presença em threads (F8)

- **Tabelas:** `mail_identities`, `mail_owners`, `mail_aliases`, `mail_threads`, `mail_messages`; anexos em `files`
  + `library_items`.
- **Ingresso:** adaptador escolhido no deploy (webhook HMAC de provedor ou MTA isolado no compose) entrega a mensagem
  crua em `POST /v1/mail/inbound` assinado com `MAIL_INBOUND_SECRET`; dedupe por `message_id`; limite de tamanho;
  spam/quarentena antes de virar thread; thread por `Message-ID`/`In-Reply-To`/`References`; anexo vira arquivo e
  dispara `ocr`/`index` (F8.3). SPF/DKIM/DMARC no subdomínio `MAIL_DOMAIN`.
- **Instrução:** só endereço em `mail_owners` (verificado por código) cria tarefa/comando; mensagem de terceiro é
  gravada com `external_data=1` e só pode responder dentro de thread/tarefa existente; nunca vira instrução de
  sistema. Anexo de terceiro é dado, não tool.
- **Saída:** `POST /v1/mail/drafts` gera rascunho; `POST /v1/mail/send` exige decisão `allow` da política/auto-review
  (ou aprovação), respeita `daily_limit`, assina com DKIM pelo relay (`MAIL_EGRESS_*`), inclui linha de assistente
  conforme configuração/região, limita taxa e nunca reenvia duplicado por `idempotency_key`. Reply-all mostra todos
  os destinatários no card de aprovação.
- **Aceite:** alias recebe e encaminha para thread; dono verificado cria tarefa; terceiro não cria; rascunho →
  aprovação → envio com DKIM; segredo/corpo não aparece em log; apagar thread remove derivados.

### 17.3 Biblioteca pessoal indexada e arquivista (F8)

- **Tabelas:** `files` (existente) + `library_items` + `library_chunks` (FTS5 + vetor em BLOB); retenção e origem.
- **Entrada:** `POST /v1/library/items` (multipart até 500 MB ou `file_id`), sha256/dedupe, scan de malware quando
  disponível, cota de 5 GB/usuário; PDF/imagem/áudio disparam `ocr`/`transcribe` e depois `index` (chunks ~800
  tokens, FTS5 + embedding local ou API via D19). Metadados de origem: e-mail, upload, reunião, câmera, página.
- **Busca/serviço:** `GET /v1/library/items?q=` faz busca híbrida (BM25 + cosseno) e devolve trecho + fonte;
  `POST /v1/library/items/{id}/share` cria link com token hash, prazo e revogação; `library_delete` apaga arquivo e
  derivados (chunks/embeddings/OCR). Conteúdo sensível cifrado em repouso; logs nunca guardam texto.
- **Aceite:** PDF/imagem/áudio indexados de forma assíncrona; busca acha trecho com fonte; share expira/revoga;
  delete purga derivados; app offline enfileira upload.

### 17.4 Guardião de recibos, assinaturas e obrigações (F8)

- **Tabelas:** `receipts`, `subscriptions`, `obligations`; fonte em `mail_messages`/`library_items`; notificações via
  scheduler e `handoff`/cards; nada de conexão bancária.
- **Fluxo:** anexo/encaminhamento em `comprovante@` ou upload na biblioteca → job `ocr`/extração com schema (LLM só
  se houver chave; regex/regras como fallback) → `receipts` com `confidence`; confiança baixa ou conflito vira card de
  confirmação (comando Fase B). Assinatura recorrente faz upsert em `subscriptions` e guarda `price_history_json`;
  trial/renovação/garantia viram `obligations` e lembretes; previsão mensal sai de consulta simples.
- **Ação:** cancelar/contestar é job `browser` (F9) com política/aprovação e navegador remoto; nunca automático por
  padrão. Dados financeiros cifrados/retenção 24 m; "esquecer" remove recibo/assinatura/fonte derivada.
- **Aceite:** recibo encaminhado vira linha com fonte; ambíguo pergunta; vencimento gera lembrete; previsão mensal
  confere; cancelamento só com aprovação; nenhum segredo bancário armazenado.

### 17.5 Navegador remoto persistente e takeover (F9)

- **Tabelas:** `browser_sessions` (cifradas); evidências em `files`/`library_items`; auditoria de sessão/takeover.
- **Execução:** Chromium/Playwright no `agent-host` sem porta pública; sessão criada por site (allowlist), storage
  state/cookies cifrados com chave em arquivo 0600, TTL de inatividade e revogação; `browser`/`browser_session` e
  monitores podem reutilizar a sessão; SSRF/allowlist de rede e limites de CPU/RAM/timeout.
- **Stream/takeover:** `WSS /v1/browser/sessions/{id}/stream` proxy do `agent-host` pelo `agent-server` (443) com
  frames comprimidos em taxa/ resolução limitadas; `takeover` exige auth do dispositivo + aprovação (ou regra
  `allow` para o dono), pausa o agente e emite grant de input de curta duração; `release` devolve ao agente e expira
  o grant. Input nunca é aceito sem grant; downloads vão para `files`; segredo só pelo cofre (§17.10).
- **Aceite:** sessão sobrevive a restart do app; takeover resolve login/2FA/captcha e devolve; cookies não aparecem
  em log/API; `DELETE`/esquecer revoga e apaga; sem VPS o app usa WebView; host sem porta pública.

### 17.6 Hub OAuth e MCP (F9)

- **Tabelas:** `connections` (saída), `mcp_clients` (entrada), `mcp_requests`; tokens cifrados/ hash; auditoria.
- **Saída:** `POST /v1/oauth/{provider}/start` gera `state` assinado + PKCE e devolve URL; callback na 443 valida
  `state` de uso único, troca código, cifra token em `connections`, guarda escopo e agenda refresh; `connection_revoke`
  apaga token; jobs do servidor usam a conexão conforme escopo permitido, sem expor token ao modelo/app.
- **Entrada:** `POST /v1/mcp` implementa Streamable HTTP MCP com `Authorization: Bearer` de `mcp_clients` (hash,
  escopos `read:*`/`write:*`/`run:*`, rate limit). Ferramentas são allowlist curada: leitura de dados do servidor
  (biblioteca, sentinelas, recibos, resumo de salas) responde direto; leitura/escrita de dados do app vira
  `command`/`mcp_requests` respondido pelo celular (se offline, expira com erro claro ou devolve snapshot somente
  leitura se configurado); escrita sempre passa pelo gate F7 (aprovação ou regra `allow` explícita). Nunca expor
  cofre, arquivos arbitrários, shell, ferramentas de sistema ou segredos.
- **Aceite:** OAuth conclui e renova; cliente MCP externo lista ferramentas permitidas e lê memória; escrita
  enfileira aprovação; revogar token corta acesso em <1 min; chamada negada/expira não executa; tudo em audit.

### 17.7 Sentinelas de tópico (F10)

- **Tabelas:** `watch_topics`, `watch_evidence`; snapshots em `files`; scheduler F2; Playwright/F4.
- **Ciclo:** cada sentinela tem fontes (URL/RSS/etc.), agenda, filtros, orçamento e quiet hours; o scheduler cria
  coleta `http`/`browser` (sem modelo), normaliza/salva snapshot e calcula hash/diff; comparação semântica via
  embeddings local/API; só grava `watch_evidence.changed=1` e acorda `agent` (quando a rotina pedir) se a mudança
  passar do limiar/filtro; evidência guarda fonte, horário, sha256 e snapshot. Digest periódico sai por card/handoff/
  e-mail (§17.2).
- **Guardas:** somente leitura; allowlist SSRF; respeito a robots/ToS; sem bypass de captcha/paywall; orçamento e
  frequência limitados; apagar tópico remove evidências/snapshots (90 d de evidência).
- **Aceite:** sentinela com 3 fontes; ruído não notifica; mudança relevante chega com fonte/snapshot; pausar e
  apagar funcionam; custo fica no teto.

### 17.8 Briefing e pós-briefing de reuniões (F10)

- **Tabelas:** `meetings`, `meeting_media`; brief/ata em `files`/`library_items`; tarefas/memória continuam no app
  via handoff/comando.
- **Preparo:** ao criar/atualizar evento (calendário sincronizado via app/API), monta brief com pessoas, threads
  (`mail_messages`), documentos da biblioteca, tarefas abertas (via fila do app) e achados de sentinelas; salva
  `brief_json` e entrega card/handoff; sem bot em chamada e sem gravação automática.
- **Pós:** `POST /v1/meetings/{id}/notes` recebe áudio/notas com `consent_at`; job `transcribe` (ffmpeg + Whisper
  local ou API via D19) gera transcrição/segmentos; job `agent` extrai decisões, compromissos e perguntas, devolve
  sugestões de tarefa/memória/follow-up (rascunho de e-mail F8); o app confirma antes de criar. Retenção padrão 30 d
  configurável; `DELETE /transcript` apaga mídia/transcrição/derivados; redigir tópicos sensíveis antes do modelo.
- **Aceite:** evento gera brief com citações; áudio volta com transcrição/decisões; tarefas são sugestões; apagar
  remove; nenhuma chamada de vídeo é ingressada.

### 17.9 Salas de projeto persistentes (F11)

- **Tabelas:** `rooms`, `room_agents`, `room_tasks`, `room_messages`; workspace em `/data/rooms/<room>/<agent>` e
  `/shared` no volume; arquivos compartilhados vão para `files`/biblioteca.
- **Runtime:** criar sala valida teto **3–4 agentes** e orçamento/tempo; tarefas são jobs `agent` com instruções,
  escopo de memória, modelo e workspace próprios; o líder decompõe, atribui (`owner_agent_id` único), revisa e
  responde ao usuário; especialista só fala no canal da sala (não recebe canal direto com o usuário); arquivos
  transferidos passam por `files` com sha256; `room_pause`/`room_cancel` cancelam jobs/kill tree; custo vai para
  `usage`; sem multi-tenant.
- **Aceite:** sala com 3 agentes, delegação/revisão, especialista sem DM, arquivo compartilhado, pausa/cancelamento
  efetivos, orçamento respeitado, memória isolada por sala e retenção de 90 d após fechar.

### 17.10 Cofre de ação (F12)

- **Tabelas:** `vault_items` (cifra do cliente, nonce, metadados; servidor não guarda claro); auditoria sem valor.
- **Formulário privado:** o app pede um grant de preenchimento (`POST /v1/vault/fill`) ligado a usuário, dispositivo,
  sessão de navegador e seletor; o celular autentica com biometria e envia o valor num canal TLS efêmero que o
  servidor repassa em memória ao `agent-host` para `page.fill`/`type`; o buffer é zerado, nada é persistido/logado,
  e o modelo recebe só `filled: true/false`. TOTP/passkey: o código nasce no celular (semente no cofre local ou
  selada) e usa o mesmo canal; primeiro uso por origem pede consentimento no app.
- **Pagamento:** `vault_payment_request` só existe se houver emissor parceiro; gera cartão/token de uso único com
  teto de valor e comerciante, sempre aprovado por card/biometria fora do modelo; sem parceiro, a compra segue
  manual com formulário privado. Segredos nunca em prompt, transcript, card, log ou backup em claro; restore do
  cofre cifrado testado.
- **Aceite:** segredo digitado no celular chega ao campo sem aparecer em lugar nenhum; grant expira e é de uso
  único; origem nova pede consentimento; item revogado não preenche; limite de compra respeitado; restore testado.

## 18. Pontos em aberto da revisão 2

1. **E-mail no domínio do usuário:** adaptador de provedor (webhook) como padrão, ou MTA isolado no compose; subdomínio
   dedicado (`mail.`/`agente.`). Recomendação: adaptador de provedor + relay de saída, mantendo só 443 exposto.
2. **Emissor do cartão de uso único:** nenhum parceiro definido; sem emissor, F12 entrega só formulário privado +
   TOTP/passkey e a compra continua manual.
3. **Whisper/embeddings locais vs API:** rodar modelo pequeno no `agent-host` quando couber nos limites de CPU/RAM;
   senão usar API com chave D19 e limite diário.
4. **MCP OAuth para clientes de terceiros:** começar com bearer token por cliente (mais simples e revogável);
   OAuth dinâmico só se houver demanda.
5. **Esquema de política e escopos MCP:** manter JSON mínimo (permitir/perguntar/negar + orçamento + quiet hours) e
   escopos `read:*`/`write:*`/`run:*`; revisar no aceite da F7.
6. **Retenção de áudio/transcrição de reuniões:** padrão 30 dias configurável por reunião; consentimento explícito
   obrigatório e expurgo de derivados ao apagar.
