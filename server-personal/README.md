# agent-personal-server (`server-personal/`)

Personal server for the Agent app: `agent-server` (public through Traefik on 443 → internal 8080) and `agent-host` (internal 8081, no published port). Bun + TypeScript, zero runtime dependencies, SQLite in WAL mode at `${DATA_DIR}/data.db`, files under `${DATA_DIR}/files`.

## Environment

Copy `.env.example` to `.env` (`chmod 600`) and fill the values. Real secrets never go in compose files or git.

| Variable | Required | Notes |
| --- | --- | --- |
| `DATA_DIR` | no (default `/data`) | Database and files volume root. |
| `PORT` | no (default `8080`) | Internal listen port of `agent-server`. |
| `PUBLIC_URL` | no | Public base URL behind Traefik. |
| `ALLOW_REGISTRATION` | no (default `0`) | When `1`, new accounts may register after the first one. |
| `SIGNUP_TOKEN` | no | When configured, a request bearing this token may register after the first account. Min 8 chars. |
| `SERVER_MODEL_DAILY_LIMIT` | **yes** | Positive integer; missing/zero/negative/non-integer refuses startup. |
| `AUTO_REVIEW_DAILY_LIMIT` | **yes** | Positive integer; same validation. |
| `SERVER_MODEL_KEY_FILE` | no | Optional 0600 file with the dedicated model key. If configured it must exist and have no group/other permission bits. Plain `SERVER_MODEL_KEY` env is refused. |
| `AUTO_REVIEW_KEY_FILE` | no | Optional 0600 file for the auto-review classifier key. Plain `AUTO_REVIEW_KEY` env is refused. |
| `HOST_INTERNAL_SECRET` | **yes** | At least 32 characters; shared HMAC secret between `agent-server` and `agent-host`. |
| `BACKUP_ENCRYPTION_KEY` / `BACKUP_ENCRYPTION_KEY_FILE` | backups | Off-VPS AES-256-GCM backup key (env or 0600 file). Required by backup/restore-test commands; never stored in the database or the backup. |
| `SERVER_MODEL_BASE_URL` | no | OpenAI-compatible provider base URL (default `https://api.openai.com/v1`); tests point it at a fake provider. |
| `SERVER_MODEL_NAME` | no | Model name used by server model routines (default `gpt-4o-mini`). |
| `AGENT_HOST_URL` | no | Internal host URL used by `agent-server` (default `http://agent-host:8081`). |
| `AGENT_DOMAIN`, `TRAEFIK_CERT_RESOLVER` | compose | Traefik routing labels (defaults `agent.example.com`, `letsencrypt`). |

Secret values loaded into config (host secret, signup token, key file contents) are registered as canaries and redacted from every JSON log line.

## Run locally

```bash
cd server-personal
bun install            # no runtime deps; just creates the lockfile if needed
bun test               # full test suite (temp dirs only, never /data)
DATA_DIR=/tmp/agent-data HOST_INTERNAL_SECRET=... SERVER_MODEL_DAILY_LIMIT=50 AUTO_REVIEW_DAILY_LIMIT=100 \
  bun run src/server/main.ts
curl http://127.0.0.1:8080/health
```

The server runs migrations automatically on startup and refuses to start when migrations fail or are incomplete.

## Migrations

Migrations are numbered SQL files in `src/db/migrations/` (`001_foundation.sql`, `002_scheduler_jobs.sql`, ...). `runMigrations(db, {dbPath})`:

- acquires `${dbPath}.migrate.lock` and refuses a held lock;
- verifies stored `schema_version` checksums against the SQL files;
- makes a pre-migration backup copy `data.db.bak.<timestamp>` when applying a new migration to an existing schema (via `PRAGMA wal_checkpoint(TRUNCATE)` + file copy);
- applies each migration in a transaction with its `schema_version` row.

Manual run:

```bash
cd server-personal
bun run src/db/migrate.ts
```

Migrations are additive; never edit an applied SQL file (its checksum will fail) — add the next numbered file.

## Backup (encrypted, 14 daily + 8 weekly)

The live state is `${DATA_DIR}/data.db` (SQLite WAL) and `${DATA_DIR}/files`. `createBackup` takes a consistent snapshot with `VACUUM INTO`, adds the `files/` manifest and contents, then encrypts the archive with AES-256-GCM using `BACKUP_ENCRYPTION_KEY` (or `BACKUP_ENCRYPTION_KEY_FILE`, 0600). Backups are written to `${DATA_DIR}/backups/backup-<UTC>.enc` (0600) and contain no secret files/keys (`.env`, `server_model_key`, `*.key`, etc. are excluded) and no plaintext secret columns (the schema stores only hashes/ciphertext). The key itself is never written into the backup or database.

```bash
# one-shot backup (from the server container or host)
bun run backup
# or inside compose:
docker compose exec agent-server bun run src/observability/backup.ts

# copy the newest .enc off the VPS to your encrypted off-site storage
```

Retention keeps the newest backup per UTC day for 14 days plus one per older ISO week for 8 weeks; same-day bursts only retain the newest file and never consume another day's slot. Older files are pruned automatically after each backup. The server's background backup loop also runs a restore-test on the newest encrypted backup when the last successful test is older than 24h (configurable via `restoreTestIntervalMs` / `runBackupMaintenance`). Set `BACKUP_OFFSITE_DIR` (mounted off-host directory) to copy each new encrypted `.enc` file 0600 after creation as a deploy hook; copying off the VPS itself remains an operator deployment decision. A backup without `BACKUP_ENCRYPTION_KEY` fails cleanly and increments `backup_failures_total`; restore with the wrong key or a corrupt file fails closed.

Pre-migration `.bak.*` files sit next to `data.db` and are only a convenience for rollback; they are not encrypted and are not part of the 14/8 backup retention.

## Restore and monthly restore test

Monthly restore test (restores into a temporary directory under `${DATA_DIR}/restore-tests`, verifies `PRAGMA integrity_check`, `schema_version`, every table's row count and sample data, then records the timestamp in `kv_state`, audit and metrics):

```bash
# newest backup automatically, or pass --backup /data/backups/<file>.enc
bun run restore-test -- --backup /data/backups/backup-YYYYMMDDTHHMMSSmmmZ.enc
```

On success the command exits 0 and prints `{"ok":true,"testedAt":...}`; failures (wrong key, truncation, hash mismatch, row-count/sample mismatch) exit non-zero and increment `backup_restore_test_failures_total`. The last restore-test time is exposed by `GET /v1/status` (`health.backup.lastRestoreTestAt`) and `backup_last_restore_test_timestamp_seconds`.

Manual restore onto a fresh volume:

```bash
docker compose stop agent-server agent-host
# decrypt/restore into a temp dir with the command above, then copy the verified data:
cp <restored-dir>/data.db /data/data.db
rm -f /data/data.db-wal /data/data.db-shm
cp -a <restored-dir>/files/. /data/files/
docker compose start agent-server agent-host
curl -fsS http://127.0.0.1:8080/health
```

## Retention

`runRetention(db, { now, metrics, logger })` purges expired rows in batched transactions (500 rows per batch), logs the counts and records `retention_purged_rows_total{table=...}`, `retention_runs_total`, `retention_failures_total`, audit event `retention.purge` and `kv_state.retention.last_purge`:

| Table | TTL |
| --- | --- |
| `sync_changes` | 30 days |
| `jobs` | 90 days |
| `webhook_receipts` | 7 days |
| `audit` | 400 days |
| `usage` | 24 months (730 days) |
| `mail_messages` | 180 days (when present) |
| `watch_evidence` | 90 days |
| `receipts`, `subscriptions`, `obligations` | 24 months |
| `room_messages` | 90 days |
| `mcp_requests` | 30 days |
| `approvals` | 400 days |
| `meeting_media` | 30 days |

The server starts the scheduler tick (30s), job dispatcher loop, daily retention loop and daily backup/restore-test loop (when `BACKUP_ENCRYPTION_KEY` is configured) only when run as the server process (`bun run src/server/main.ts`); tests call the functions directly. Every table in `sqlite_master` has either a retention rule or a documented exemption in `RETENTION_EXEMPTIONS` (enforced by a meta-test). Retention also removes webhook large-body dirs, monitor workspaces, and calls agent-host `/internal/retention` (signed) to sweep old host workspaces on its separate volume; deleting a webhook/monitor removes its body/workspace files; disabling/rotating a webhook keeps queued large-body payloads until delivery/skip or deletion. Tables from later phases are skipped until they exist.

## Scheduler and jobs notes

- `tick(now)` claims `schedule_runs(schedule_id, slot)` before dispatch; a slot missed by more than 10 minutes runs once with a delay note; overlapping slots for the same schedule are skipped while a prior run is queued/running.
- Routine `location`: `server` dispatches on the server; `phone` is left to the phone (never dispatched by the server); `auto` chooses the phone when a non-revoked device's `last_seen` is within 60s, otherwise the server. Routine definitions mirror via `POST /v1/routines`, `DELETE /v1/routines/:id`, and sync push entity `routine`/`schedule`.
- Server model routines use only `SERVER_MODEL_KEY_FILE` (0600) against the configured provider; missing key or daily cap refuses with audit and a failed handoff, never a provider call. Usage rows (`kind='server_model'`, quantity 1 per call) are reserved atomically under `SERVER_MODEL_DAILY_LIMIT` and refill on the next UTC day.
- Completed routine jobs produce Phase A `entity=handoff` sync changes (`{jobId,ref,title,state,result,host,endedAt}`) and `command_result` changes for command jobs.
- `agent-host` internal endpoints (`/internal/run`, `/internal/cancel`) require HMAC (`x-agent-timestamp`, `x-agent-signature`). Scripts get an env allowlist, isolated `/data/workspaces/<jobId>`, capped output, network fetch allowlist and process-tree kill on timeout/cancel; HTTP worker enforces SSRF/redirect revalidation, timeout and 10 MB cap.

## Operations

- Logs are one JSON object per line (`time`, `level`, `service`, `msg`, request fields); configured secret canaries are replaced with `[REDACTED]`.
- `GET /health` is liveness/readiness (`status`, `db`, `migrations`); it returns 503 when the DB or migration state is unhealthy.
- `GET /metrics` requires authentication: either a configured static `METRICS_TOKEN` (header `x-metrics-token` or Bearer) or a valid device bearer token; unauthenticated scrapes get 401. Public endpoints (`/v1/webhooks/:id` receive, `/v1/mail/inbound`, `/v1/oauth/callback`, `/v1/library/content/:token`) are IP rate limited; `X-Forwarded-For`/`X-Real-IP` are trusted only when the peer is in `TRUSTED_PROXY` (comma-separated IP/CIDR list, default loopback) so spoofed headers from direct clients are ignored.
- `agent-host` runs in a separate compose service with its own `agent-host-data` volume (never the server `agent-data` DB/keys), no `env_file`, read-only root, tmpfs `/tmp`, dropped capabilities and `no-new-privileges`. Scripts still run in per-job workspaces with env allowlist/memory flags; full OS-level filesystem isolation (seccomp/bubblewrap/per-job container) is a deployment decision documented in the Dockerfile.
- `GET /v1/status` (authenticated) is app-facing: server version, queue counts, last job summary, DB/migrations health, backup/restore timestamps and mail/browser/index placeholders.
- Audit and usage records are persisted in `audit` and `usage`, redacted on log output.
- `agent-host` has no `ports:` mapping in `docker-compose.yml`; only `agent-server` carries Traefik `websecure` labels. Healthchecks poll `/health` inside each container.

## Policy, approvals, kill switch and activity

- Policies are versioned per user: `GET/PUT /v1/policies` with `{version, rules}`. `PUT` validates bounds, quiet hours (IANA timezone), limits caps (`money_cents`, `tokens`, `messages`, `jobs_per_day`) and approval TTL (60..86400s, default 900); a stale version returns `409`. Evaluation is most-specific-rule first (`tool+action` > `tool` > scoped target > global); unknown/external actions default to `ask` (deny on limits/quiet hours, fail closed on invalid policies).
- Approvals: `GET /v1/approvals`, `POST /v1/approvals/{id}/respond` (owner auth, `{decision:"approve"|"deny"}`) and the public decision page `GET/POST /a/{token}`. Tokens are `base64url(HMAC-SHA256(APPROVAL_HMAC_KEY, id|action_hash|exp|nonce))` (when `APPROVAL_HMAC_KEY`/`_FILE` are unset a domain-separated key is derived deterministically from `HOST_INTERNAL_SECRET` and `approvalHmacKeySource="derived"`); only the hash and nonce are stored. `SERVER_MODEL_KEY_FILE` and `AUTO_REVIEW_KEY_FILE` must be distinct and are both validated at startup. Secret-shaped action fields are redacted before storage/render. State changes are transactional and single-use (`consumeGrant`), with 403/410 responses and no side effects on tamper/expiry/reuse. The decision page sends `Cache-Control: no-store` and a strict CSP.
- Kill switch: `POST /v1/control/pause` and `/resume` with `{scope:"global"|"agent"|"routine"|"job", id?, reason?}`. Paused flags block scheduler ticks, queue claims, dispatcher execution and host worker starts; pausing cancels matching queued/running jobs through `agent-host` (process-tree kill) and pushes the pause to `agent-host` (`POST /internal/pause|/internal/resume`, signed) so in-flight script/OCR/transcribe/browser page/session/monitor work aborts, browser actions are checked before each step, and engines are closed. The central policy gate (`gateEffect`) denies any gated effect (mail, browser jobs/takeover, MCP writes/runs, webhooks, guardian cancel/dispute, vault payment, routines, rooms, sentinels, library mutations, jobs) with `killswitch_paused` while a matching global/agent/routine/job flag is active, before policy rules or approval records are created. `agent-host` also registers monitor/session activities for signed `/internal/cancel`. Audit events `control.paused`, `control.resumed`, `control.jobs_cancelled`.
- Activity: `GET /v1/activity?from=&to=` aggregates redacted actions/denials/costs/outputs and a weekly summary from audit/usage/jobs.
- Policy gate: `src/policy/gate.ts` runs before external effects (jobs, routines, webhooks, commands, monitors, library mutations). Library routes gate `tool:"library"` with `scope:"tool"` and explicit actions `create`, `retry`, `share`, `revoke`, `delete`, `purge`, `retry_deletes`; `ask` (including the no-policy default) or `deny` performs no library/file/job side effect, `grantId` approval is single-use, and the trusted async index job carries `_gatePassed` only after the gate (external payloads can never supply `_`-prefixed flags). `allow` still runs the separate fail-closed auto-review (`AUTO_REVIEW_KEY_FILE`, `AUTO_REVIEW_DAILY_LIMIT`) for external text output; timeout/error/invalid JSON/missing key returns `ask` or `deny`, never `allow`. Inputs are redacted before review; rules cannot disable the gate.

## Webhooks and inbound mail

- `POST /v1/webhooks` creates an endpoint and returns its secret once; secrets are encrypted at rest (AES-256-GCM using `GENERIC_SECRET_KEY` or derived key) and never listed/logged. `GET/PATCH/DELETE /v1/webhooks/{id}`, `POST /v1/webhooks/{id}/rotate` (or PATCH `{rotate:true}`). `POST /v1/webhooks/{id}` receives signed deliveries: headers `webhook-id`, `webhook-timestamp`, `webhook-signature: sha256=base64(HMAC-SHA256(secret, timestamp + "." + deliveryId + "." + rawBody))`, 5-minute window, 512 KiB body cap, 7-day receipt dedupe (202 first / 200 duplicate, no refire), optional `event_type` + JSON Pointer filters (<=128 chars per pointer), SSRF-checked outbound retries with exponential backoff.
- Accepted payloads are untrusted external data through the policy gate into a job/handoff (never raw instructions). Bodies >60,000 chars are saved under `${DATA_DIR}/files/...` with only a bounded preview in jobs/approvals.
- Accepted (`allow`) deliveries for webhooks with `destinationUrl` also enqueue a durable `webhook_outbound` job (id/body only; no secret in payload). Each attempt re-reads the enabled webhook, decrypts the current secret and sends with the SSRF-pinned fetch helper, retrying 5xx/429 at 1s/2s/4s (4 attempts max); disabled/deleted webhooks are skipped and rotated secrets apply per attempt. Disable/rotate keep queued large-body payload files so the job can still be skipped or delivered with the new secret; deleting a webhook removes its large-body payload directories and queued outbound jobs for it stop with `webhook_not_found` before any network call. Outbound fetch/DNS pinning applies to retries, sentinel collection and the HTTP worker; Chromium page sessions route through a loopback pinned proxy.
- `POST /v1/mail/inbound` (no SMTP listener, no port 25): `MAIL_INBOUND_SECRET` required (503 otherwise), headers `x-mail-timestamp` + `x-mail-signature` (hex HMAC-SHA256 of `timestamp.rawBody`), 5-minute window, 1 MiB body cap, `message_id` dedupe per user, >60k body file+preview, payload marked untrusted external data. Mail transport adapters live in `src/mail/transport/`: inbound provider webhook adapter and HTTPS-443-only outbound relay (`MAIL_EGRESS_URL`, `MAIL_EGRESS_API_KEY_FILE`, `MAIL_EGRESS_FROM`, daily limit hook, idempotency key, DKIM/DMARC headers). Missing outbound config refuses clearly (`mail_egress_not_configured`).

## Monitors, commands, FCM, files, pages and vault

- Monitors: `GET/POST/PATCH/DELETE /v1/monitors` (+ `POST /v1/monitors/{id}/run`). Script monitors use the existing ESM contract (`WATCH_STATE` env; last stdout JSON line `{fire,message,state}`), and page monitors run the `goto/click/type/waitFor/text` DSL through the browser worker. The scheduler persists state JSON, handles timeout/invalid output without corrupting prior state, and on fire goes through the policy gate to a notification/handoff (never a direct model call). Kill-switch pauses are honored.
- Commands: `POST /v1/commands` (policy gated) writes `entity=command` sync change `{commandId,routineId,prompt,dueAt,payload,expiresAt}`; retries with an existing `commandId` return the original command before policy/grant checks (idempotent even under ask or after grant consumption). `POST /v1/commands/{id}/ack` accepts `{commandId,state:"done|failed|expired",result?,endedAt}`, is idempotent on retry and writes `command_result` changes. Expiry is checked on pull, after long-poll waits and on ack; expired pending commands are withdrawn from pull and only their `command_result` expired change is delivered.
- Optional FCM: when `FCM_SERVER_KEY_FILE`/`FCM_SERVER_KEY` + `FCM_PROJECT_ID` (or `FCM_ENDPOINT`) are configured, every server-authored sync change (commands from routes/MCP/app-data/guardian, sync push, handoff/routine results, monitor fires, approval decisions) notifies through a central wake wrapper and sends a data-only `{message:{token,data:{type:"sync"}}}` wake to registered `push_token` devices; invalid tokens are removed, failures never fail command/sync creation, payload/secrets are never sent. Unconfigured is a no-op. Devices register, rotate or clear their own token with authenticated `PATCH /v1/devices/me` (`pushToken`/`push_token` + `platform`, string/null, blank clears; audit `device.push_updated`; responses/list never return the token). The app registers/rotates only when built with `-Pfcm=true` and stores the token hash, not the token; a data-only sync hint wakes only the normal pull.
- Files: `POST /v1/files` (raw or multipart, <=500 MB), `GET /v1/files`, `GET /v1/files/{id}`, `GET /v1/files/{id}/content` (owner-only, `no-store`), `DELETE /v1/files/{id}`. Layout `${DATA_DIR}/files/<user>/<id>/<name>`, sha256 dedupe within user, 5 GB/user quota (413), path traversal rejection, temp+fsync+rename writes, refcount/blob cleanup, no content logs.
- Private pages/share links: `POST/GET/DELETE /v1/pages`, `POST/GET/DELETE /v1/shares`, `POST /v1/shares/{id}/revoke`, public `GET /p/{token}` with rate limiting, 32-byte token shown once (hash stored), configurable TTL (`SHARE_LINK_TTL_SECONDS`, default 7 days), expired/revoked 410, unknown 404, escaped markdown/HTML, `Cache-Control: no-store` and strict CSP. Tokens in `/a/` and `/p/` URLs are redacted from logs/metrics.
- Vault envelope: `GET/POST /v1/vault/items`, `GET/DELETE /v1/vault/items/{id}` store only `{id,label,origin,ciphertext,nonce,algorithm,createdAt}` metadata/ciphertext; plaintext/secret-shaped fields (`password`, `value`, `code`, `cvv`, `pan`, ...) are rejected with 422, owner isolation is enforced, logs/audit carry ids only, backups contain ciphertext only, and the server never decrypts.

## Browser worker and image notes

- The internal host supports `kind:"browser"` jobs via `src/host/workers/browser.ts`: system Chromium headless is spawned with `Bun.spawn`, driven over native CDP (loopback-only remote debugging, no public port, one page context, limits 120s / 1 GB / 1 context), with output confined to the job workspace `output/` directory. Every navigation is checked by the SSRF guard (`src/security/ssrf.ts`: only http(s), ports 80/443 unless explicitly allowed, no userinfo, private/loopback/link-local/metadata/multicast IPv4+IPv6, DNS resolution checks and redirect revalidation). No Playwright or other npm dependency is used.
- The Docker image installs Chromium as a system binary (`CHROMIUM_BIN=/usr/bin/chromium`). Verify inside the image or host with `chromium --version` (or set `CHROMIUM_BIN` to your binary); if Chromium is unavailable browser jobs fail clearly with `chromium_unavailable` while all other workers keep working.
- Sensitive at-rest fields are encrypted with AES-256-GCM AAD-bound crypto helpers (migration `012_sensitive_encryption.sql`): mail message/draft bodies, inbound raw/preview/large body files, subscription amounts/currency/price history, and meeting summaries/extractions (suggestions/transcripts were already ciphertext). Retention purges associated files/blobs/derivatives (job and room workspaces, mail attachments/inbound files, watch snapshots, meeting media per `retention_days`, guardian derivatives) and delete/forget paths remove sync/handoff/notification derivatives while preserving deleted tombstones.
- Migrations now include `003_policy.sql` through `013_approval_decided_by.sql`; all are additive and checksummed as before.

## Rev 2 capabilities (F8-F12)

- **Mail (F8.1-F8.2):** `GET/PUT /v1/mail/identity`, `GET /v1/mail/threads[/{id}]`, `DELETE /v1/mail/threads/{id}`, `POST/GET /v1/mail/drafts`, `POST /v1/mail/send`. Inbound `/v1/mail/inbound` still HMAC-gated and now also threads messages (`unique(user_id,message_id)`), flags verified owners vs external untrusted mail, and imports attachments to the library. Drafts never send; reply-all expands and returns all recipients; send requires policy gate + approval/auto-review fail-closed (grant-bound, single-use), daily limit, idempotency key and DKIM relay through the existing outbound adapter; assistant disclosure line is appended; bodies are never logged. Deleting a thread purges bodies, attachments, library derivatives and share links; retention 180d.
- **Library (F8.3-F8.4):** `POST/GET /v1/library/items`, `GET/DELETE /v1/library/items/{id}`, `GET /v1/library/search?q=&mode=hybrid`, `POST /v1/library/items/{id}/share`, `DELETE /v1/library/shares/{tokenHash}`, public `GET /v1/library/content/{token}`, `GET /v1/library/usage|retention`, `POST /v1/library/purge-by-origin`. Uploads (multipart or JSON/fileId) dedupe by sha256, 5 GB quota, 500 MB/file, chunk ~800 tokens, local deterministic or API embeddings recorded, optional OCR/transcribe adapters via host system tooling (fakes in tests), sensitive content encrypted at rest (original + chunks + derivatives, FTS empty for sensitive; search decrypts in code), hybrid BM25+cosine top-K<=20 excerpts/citations, share TTL/revoke, delete purges original file/chunks/FTS/embeddings/derivatives/share tokens with `pendingDelete` retry semantics. Every library mutation is policy-gated server-side (`tool:"library"`, actions `create|retry|share|revoke|delete|purge|retry_deletes`, scope `tool`, target origin for create/purge, item id for item actions, `pending` for retry-deletes); no policy defaults to `ask` (202 approval-required, no side effect), deny returns 403 `policy_denied`, kill-switch pause returns 403 `killswitch_paused`, explicit allow proceeds, and heavy multipart uploads are only saved after the gate.
- **Guardian (F8.5-F8.6):** `POST /v1/guardian/extract`, `GET /v1/receipts[/{id}]`, `POST /v1/receipts/{id}/confirm`, `GET/POST/PATCH /v1/subscriptions`, `GET /v1/obligations`, `POST /v1/obligations/{id}/ack|snooze`, `POST /v1/obligations/reminders/dispatch`, `GET /v1/guardian/forecast`, cancel/dispute routes. Regex extraction with optional model fallback, source+confidence; low confidence creates confirmation command and posts nothing until confirm (idempotent); encrypted merchant/financial payloads, price history upsert, deterministic SQL monthly forecast by currency, reminders via handoff/card, cancel/dispute only enqueues a browser job after policy + approval; no bank module/route; forget purges derived; 24m retention.
- **Browser sessions & takeover (F9.1-F9.2):** `GET/POST/DELETE /v1/browser/sessions`, profile endpoint (encrypted at rest with 0600 key/derived key, never returned/logged), `BROWSER_MAX_SESSIONS` eviction, inactivity TTL wipes profile, allowlist/SSRF, `browser_session_summary` sync entity, `POST /v1/browser/jobs` reusing the browser action contract. Session action DSL includes `{type:"dialog", action:"accept"|"dismiss", promptText?}` mapped to CDP `Page.handleJavaScriptDialog` (bounded promptText <=4000; engines without dialog support fail honestly). WSS `GET /v1/browser/sessions/{id}/stream` requires `Authorization: Bearer` only (query tokens are rejected so they never leak into logs), read-only default, frame/size/resolution/rate/idle limits; device/session authorization is re-checked on every message and device revocation or session expiry/eviction/revocation closes active sockets immediately. `POST .../takeover` approval-gated + pauses agent via kill switch and cancels/aborts that session's queued/running jobs, short input grant bound user/device/session, `POST .../release` revokes grant and resumes; input rejected without/after release/expired; revoke closes streams; metrics for takeover duration.
- **OAuth & MCP hub (F9.3-F9.4):** `POST /v1/oauth/connections/start` signed single-use state + PKCE (hash stored, encrypted verifier), public `GET /v1/oauth/callback` HTTPS exchange, tokens encrypted at rest, `GET /v1/connections` masks, `DELETE /v1/connections/{id}` calls provider revoke + deletes. OAuth callback consumes state before the token exchange (single-use; a transient exchange failure requires starting a new connection, never replaying the callback). `getConnectionAccessTokenForJob`/`runOAuthConnectionJob` are **library-only** policy-gated helpers for future outbound connectors/jobs: no HTTP route calls them and no job kind currently emits OAuth calls; tokens never enter API responses, logs or audit. `GET/POST /v1/mcp/clients`, `POST .../tokens` plaintext once/hash stored, `GET/DELETE /v1/mcp/tokens`, `DELETE /v1/mcp/clients/{id}`, `POST /v1/mcp` Streamable HTTP JSON-RPC `initialize`/`tools/list`/`tools/call` with Bearer token, scoped `read:*`/`write:*`/`run:*`, rate limit, curated catalog excluding vault/system/shell/files/secrets/phone tools, app-data via command queue/explicit snapshot expiry, writes policy-gated, malformed/oversized JSON-RPC bodies still recorded in `mcp_requests`, `mcp_requests` audit 30d, revoke immediate; dynamic OAuth clients deferred.
- **Sentinels & meetings (F10.1-F10.4):** `GET/POST /v1/watch-topics`, `GET/PATCH/DELETE /{id}`, `POST /{id}/pause|resume|collect|run`, `GET /{id}/evidence`. Read-only HTTP/RSS/browser collection without model, snapshots under `${DATA_DIR}/watch/<topic>/snapshots`, sha256 dedupe `unique(topic_id,dedupe_key)` 90d, SSRF/robots, pause/budget/frequency/quiet-hours (`budget` is an integer number of cents; fractional values are rejected with 422), semantic diff/noise silence, citations mandatory (source/url/time/sha256/digest) on gated handoff/card/notification, cost tracked per sentinel; delete purges files/DB/sync. Meetings CRUD (`/v1/meetings`), `brief/prepare` cited from app-data snapshots/commands + mail/library/sentinel, no bot/join/auto-record fields/routes, notes multipart/JSON requires `consent=true` (stores consent_at), local/API transcribe adapter (fakes in tests), redaction before any model call, extracted decisions/commitments/questions + stored-only suggestions/followup draft, searchable transcript/summary, delete transcript purges media/transcript/chunks/embeddings/suggestions, 30d configurable retention.
- **Rooms (F11.1-F11.2):** `/v1/rooms/*` CRUD/agents/tasks/messages/files/pause/resume/cancel/close. Owner-only, hard 3-4 agent cap (5th rejected), scope/budget/instruction changes approval-gated, single-owner tasks, append-only messages with specialists restricted to the room channel, isolated `${DATA_DIR}/rooms/<room>/<agent>` + `/shared` dirs with traversal guards, shared files sha256+library, isolated memory namespaces, 90d message retention, `room_summary` sync. `runRoomTurn` with model provider: leader decomposes/assigns unique owners, specialists execute room-only, leader reviews/responds via handoff, shared files to library, cost/usage caps per room/agent block next turn, pause/cancel aborts active runs + cancels room jobs through dispatcher/host kill tree, scope expansion attempts suppressed, prompt injection cannot alter roles/policy.
- **Vault fill & payments (F12.1-F12.2):** `GET/POST/DELETE /v1/vault/items` unchanged ciphertext-only envelope; `POST /v1/vault/fill` creates a server-generated grant id (caller `grantId` is ignored) bound to user/device/browser session/origin/selector with `ttlSeconds<=120`, requires phone biometric + explicit consent, `POST /v1/vault/fill/{grantId}/deliver|secret|complete` rejects inactive/expired/revoked sessions and relays ephemeral secret/TOTP/passkey code in memory to host HMAC `/internal/vault/fill` -> browser engine with the session profile applied -> `type` -> buffer zeroed in finally; production agent-host defaults to the Chromium engine factory (fake engine in tests), ephemeral relay entries are scoped per user and never overwritten; never persisted/logged/audited/backed up; response only `{filled:boolean}` (+ error code); single-use replay/revoke/expiry/binding mismatch denied; TOTP code only phone-supplied. `POST /v1/vault/payment-request` without `CARD_ISSUER_PARTNER` returns manual private-form descriptor (merchant/value/currency/total, always approval-required/forceApproval) and rejects card PAN/CVV fields; no PAN/CVV columns/routes; configured partner mode validates biometric and a registered/configured adapter before the gate (unimplemented partner returns 503 `partner_not_configured` without creating an approval), then enforces single-use payment token, ceiling, merchant, currency and approved approval; vault backup/log canary clean.
- **Operations:** extend retention map with mail drafts (180d), meeting transcripts/chunks/suggestions (30d), oauth states/vault grants (1d), library shares (365d), meeting custom purge hook; `/metrics` includes new counters; `/v1/status` reports configured features and table counts. Host supports `ocr`, `transcribe`, `index`, `/internal/vault/fill` and existing browser worker. Tests use fakes/fixture engines because Chromium/ffmpeg/Whisper are system binaries not installed in CI; wire real OAuth/mail/payment/LLM providers via `.env` placeholders.
