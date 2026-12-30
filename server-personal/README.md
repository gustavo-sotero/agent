# agent-personal-server (`server-personal/`)

Personal server for the Agent app: `agent-server` (public through Traefik on 443 → internal 8080) and `agent-host` (internal 8081, no published port). Bun + TypeScript, zero runtime dependencies, SQLite in WAL mode at `${DATA_DIR}/data.db`, files under `${DATA_DIR}/files` (shared between the services as the `agent-files` volume mounted at `/data/files`; `agent-host` has its own private `agent-host-data` volume and never mounts the server `agent-data` volume or `data.db`).

## Environment

Copy `.env.example` to `.env` (`chmod 600`) and fill the values. Real secrets never go in compose files or git.

| Variable | Required | Notes |
| --- | --- | --- |
| `DATA_DIR` | no (default `/data`) | Database and files volume root. In compose `agent-server` mounts `agent-data:/data`; `agent-host` mounts private `agent-host-data:/data`. |
| `FILES_DIR` | no (default `/data/files`) | Shared file exchange volume (`agent-files`) mounted at `/data/files` in both services; the host only sees declared job files under `/data/files/<jobId>` inside the sandbox. |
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
| `BROWSER_PROFILE_KEY_FILE` | browser streams | Optional 0600 file with a dedicated key for browser profile encryption; plain `BROWSER_PROFILE_KEY` is refused and missing/invalid key fails closed; status reports configured/missing. |
| `MEETING_MAX_BYTES` | no (default 2 GiB) | Maximum meeting upload size enforced by streaming multipart; configurable integer bytes. |
| `SERVER_MODEL_BASE_URL` | no | OpenAI-compatible provider base URL (default `https://api.openai.com/v1`); tests point it at a fake provider. |
| `SERVER_MODEL_NAME` | no | Model name used by server model routines (default `gpt-4o-mini`). |
| `AGENT_HOST_URL` | no | Internal host URL used by `agent-server` (default `http://agent-host:8081`). |
| `AGENT_DOMAIN`, `TRAEFIK_CERT_RESOLVER` | compose | Traefik routing labels (defaults `agent.example.com`, `letsencrypt`). |

Secret values loaded into config (host secret, signup token, key file contents) are registered as canaries and redacted from every JSON log line.

## Deploy: DNS, Traefik TLS, Dokploy and closing registration

1. **DNS:** point `agent.<domain>` (the value of `AGENT_DOMAIN`) at the VPS. Traefik binds `websecure` (443) and obtains certificates via the configured `TRAEFIK_CERT_RESOLVER` (`letsencrypt` by default); keep ports 80/443 reachable for ACME HTTP-01 or use DNS-01 in your Traefik setup.
2. **Dokploy/Compose:** create a Dokploy Compose project from `server-personal/docker-compose.yml` and set the environment from `.env.example` in the project environment (or a host-side `.env`, `chmod 600`, never committed). Compose interpolates `AGENT_DOMAIN`, `TRAEFIK_CERT_RESOLVER` and `HOST_INTERNAL_SECRET`; `agent-server` also reads `.env` via `env_file`. Only `agent-server` has `traefik.enable=true` and `websecure` labels; `agent-host` exposes 8081 only on the internal compose network with no published port.
3. **Generate secrets** (never reuse example placeholders; the server rejects them):
   ```bash
   openssl rand -hex 32   # HOST_INTERNAL_SECRET (>=32 chars), SERVER_MODEL_KEY_FILE contents
   openssl rand -hex 32   # AUTO_REVIEW_KEY_FILE contents (separate classifier key)
   openssl rand -hex 32   # APPROVAL_HMAC_KEY_FILE, GENERIC_SECRET_KEY_FILE, BACKUP_ENCRYPTION_KEY_FILE
   openssl rand -hex 24   # SIGNUP_TOKEN / METRICS_TOKEN (optional)
   ```
   Put secret contents in files with `chmod 600` (owned/readable by the container `bun` user), mount server-only secrets read-only into `agent-server` at the paths in `*_FILE` variables (for example `/run/secrets/...`), and set `SERVER_MODEL_DAILY_LIMIT` and `AUTO_REVIEW_DAILY_LIMIT` to positive integers. `SERVER_MODEL_KEY` and `AUTO_REVIEW_KEY` plain env values are refused. `APPROVAL_HMAC_KEY` and `GENERIC_SECRET_KEY` fall back to keys derived from `HOST_INTERNAL_SECRET`; setting explicit `0600` files is recommended so rotating the host secret does not invalidate encrypted data/approval links. `BACKUP_ENCRYPTION_KEY`/`_FILE` is required for backups and restore tests; keep it off the VPS. Dedicated host secrets are mounted read-only into `agent-host` only: `BROWSER_PROFILE_KEY_FILE` is required for encrypted browser-stream profiles, and `TRANSCRIBE_KEY_FILE` is needed there only when `TRANSCRIBE_ENGINE=api`; compose mounts `./secrets/browser_profile_key` and `./secrets/transcribe_key` at `/run/secrets/...`. Server DB/provider/backup/approval secrets stay on `agent-server` only.
4. **Close registration:** the first account is always allowed. Register the owner, then set `ALLOW_REGISTRATION=0` and remove `SIGNUP_TOKEN` from the environment; restart `agent-server`. Later accounts need a single-use invite from authenticated `POST /v1/auth/invite` (body/param `inviteToken`; 10-minute expiry). Verify `GET /health` returns 200 and authenticated `GET /v1/status` shows `status:"ok"` and `capabilities.registration:false`.

## Key rotation runbook

Config and `*_FILE` contents are read once at startup: change files atomically (write temp with `chmod 600`, then rename) and restart the affected container. `agent-host` receives `HOST_INTERNAL_SECRET`, its dedicated `BROWSER_PROFILE_KEY_FILE`, and (only for API transcription) `TRANSCRIBE_KEY_FILE`; master/provider/backup/approval/DB keys stay on `agent-server`.

- **`HOST_INTERNAL_SECRET`:** shared HMAC secret for `agent-server` ↔ `agent-host` (`/internal/run`, `/internal/cancel`, `/internal/vault/fill`, `/internal/jobs/callback`, internal browser proxy and vault fill relay). Generate a new >=32-char value, update both services in the same deploy, recreate both containers. Rotating it changes any implicitly derived `APPROVAL_HMAC_KEY`/`GENERIC_SECRET_KEY` and breaks decryption of ciphertext written with those derived keys — set explicit key files before you ever need to rotate it.
- **`APPROVAL_HMAC_KEY` / `APPROVAL_HMAC_KEY_FILE`:** signs approval links and OAuth state; rotating invalidates pending approval links/tokens and pending OAuth states immediately (new ones use the new key). Restart `agent-server`; no database migration is needed.
- **`AUTO_REVIEW_KEY_FILE`:** separate classifier credential for fail-closed auto-review. Replace the file (0600) and restart `agent-server`; if missing/invalid after restart the server refuses startup, and classifier failures never become `allow`. It does not decrypt stored data.
- **`BACKUP_ENCRYPTION_KEY` / `_FILE`:** rotating only encrypts new backups. Keep the old key off-VPS until all backups encrypted with it have passed the 14-daily + 8-weekly retention window (or are deleted off-site); run `bun run backup` and `bun run restore-test` with the new key before removing the old one. Never store the key in the backup directory or DB.
- **`GENERIC_SECRET_KEY` / `_FILE`:** encrypts webhook secrets and other AES-256-GCM sensitive fields (`012_sensitive_encryption.sql`); browser profiles use the dedicated `BROWSER_PROFILE_KEY_FILE` instead. There is no automatic re-encryption command: rotating to a new value makes old ciphertext unreadable; keep the existing key (or plan a controlled reset of affected records) and back it up separately from the server volume.
- **Provider/model key files** (`SERVER_MODEL_KEY_FILE`, `AUTO_REVIEW_KEY_FILE`, `EMBEDDING_KEY_FILE`, `TRANSCRIBE_KEY_FILE`, `MAIL_EGRESS_API_KEY_FILE`, `MAIL_EGRESS_DKIM_KEY_FILE`, `FCM_SERVICE_ACCOUNT_FILE`, `OAUTH_CLIENT_SECRET_FILE`): replace the 0600 file and restart `agent-server`; `TRANSCRIBE_KEY_FILE` is also mounted into `agent-host` when API transcription is enabled (restart `agent-host` too). Old keys can be revoked at the provider after the new file is loaded. Keep model and auto-review keys separate and query `/v1/status` `capabilities.serverModel`/`autoReview` to confirm configuration.
- **Vault:** there is no server-side vault decryption key to rotate. Vault item ciphertext is client-side encrypted (`vault_items` stores ciphertext/nonce metadata only); fill secrets are ephemeral in memory for the fill request and zeroed, never persisted/logged/backed up. Revoke/delete server metadata with `DELETE /v1/vault/items/:id`; rotate client-side vault keys on the phone.

## Device and session revocation runbook

- Tokens are opaque 32-byte bearer tokens stored only as hashes; there is no JWT or session cookie. Rotation = issuing a new login/device token.
- From any other authenticated device: `GET /v1/devices` lists device ids, then `POST /v1/devices/revoke` with `{"deviceId":"..."}` sets `revoked_at`. Every subsequent HTTP request and new stream/WS authentication is rejected immediately (401) and the action is audited (`device.revoked`); metrics `devices_revoked_total`.
- Browser sessions: `DELETE /v1/browser/sessions/:id` wipes the encrypted profile, revokes active input grants and closes client/host streams (4401 `session_revoked`); `POST /v1/browser/sessions/:id/release` only ends a takeover grant and resumes the agent. Open WSS streams are authenticated at connect time, so after revoking a lost device also delete its browser sessions from a trusted device.
- If no trusted device remains, stop `agent-server`, back up the DB, and mark the lost device revoked in the DB (`UPDATE devices SET revoked_at = ... WHERE id = ...`) before restarting; never share account credentials or disable `ALLOW_REGISTRATION` as a substitute for revoking tokens. OAuth provider connections can be revoked independently with `DELETE /v1/connections/:id`.

## Alerting and on-call runbook

- **Health:** compose healthchecks poll `/health` (503 when DB or migration state is unhealthy); `/health/live` is process liveness only. Alert on `/health` non-200, restart loops, and migration mismatch (`/health` `migrations.ok:false`).
- **Metrics:** scrape `GET /metrics` with a device bearer token or `METRICS_TOKEN` (`x-metrics-token` or Bearer; unauthenticated scrapes are 401). The report includes `http_requests_total`, `http_errors_total`, queue gauges (`job_queue_depth`, `job_queue_oldest_age_seconds`, `jobs_dead_letter`, `jobs_failed`), host/job counters, `backup_runs_total`/`backup_failures_total`, `backup_restore_test_failures_total`, `retention_runs_total`/`retention_failures_total`/`retention_purged_rows_total`, browser stream/takeover counters (`browser_stream_rejected_total`, `browser_input_rejected_total`, `browser_proxy_rejected_total`, `browser_takeover_duration_ms`), mail/guardian/library/OAuth/MCP/sentinel/meeting/room/vault counters. Suggested pages: backup last success older than 26h or `backup_failures_total` increasing; restore test older than ~35 days or `backup_restore_test_failures_total` increasing; `retention_failures_total` increasing; `job_queue_oldest_age_seconds` growing with dead-letter/job failure rate; repeated `internal browser proxy rejected`/`invalid_signature` log lines.
- **Logs:** one JSON object per line (`time`, `level`, `service`, `msg`, request fields); configured canaries and secret-shaped fields are replaced with `[REDACTED]`, and `/a/`, `/p/`, `/v1/library/content/` tokens are sanitized in log paths. Investigate `unhandled request error`, `backup failed`, `retention purge failed`, `internal request rejected` and `internal browser proxy rejected` entries; never paste raw tokens or `.env` values into tickets.
- **Triage:** authenticated `GET /v1/status` gives queue/last job/DB migration health, backup/restore/retention timestamps, feature state and boolean `capabilities` (`fcm`, `mail`, `mailInbound`, `browserSessions`, `browserStream`, `vaultFill`, `vaultPayment`, `oauth`, `serverModel`, `autoReview`, `backup`, `embeddings`, `apiTranscription`, `approvalLinks`, `registration`); it never returns secret values. Use `docker compose ps`/logs and the backup/restore commands above; restore from the newest encrypted backup into a fresh volume with the documented runbook rather than editing the live DB.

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
- when `BACKUP_ENCRYPTION_KEY` (or `BACKUP_ENCRYPTION_KEY_FILE`) is configured, streams an encrypted pre-migration backup `data.db.bak.<timestamp>.enc` (formatted like regular backups, mode 0600) before applying migrations to an existing schema (after `PRAGMA wal_checkpoint(TRUNCATE)`); without a backup key no plaintext `.bak` copy is created or left next to `data.db`;
- applies each migration in a transaction with its `schema_version` row.

Manual run:

```bash
cd server-personal
bun run src/db/migrate.ts
```

Migrations are additive; never edit an applied SQL file (its checksum will fail) — add the next numbered file.

## Backup (encrypted, 14 daily + 8 weekly)

Backup archives the complete live state under `${DATA_DIR}` — SQLite `data.db` (consistent `VACUUM INTO` snapshot), `files/`, `watch/`, `rooms/`, `workspaces/`, `monitors/` and `browser-profiles/` — writes a manifest, then streams the archive through AES-256-GCM using `BACKUP_ENCRYPTION_KEY` (or `BACKUP_ENCRYPTION_KEY_FILE`, 0600). Encryption and restore are chunked (default 1 MiB buffers) in the `AGBK1`/`agent-backup-v1` format, so large library/meeting files (500 MB/2 GB scale) round-trip without holding the full archive in memory. Backups are written temp+fsync+rename to `${DATA_DIR}/backups/backup-<UTC>.enc` (0600) and contain no secret files/keys (`.env`, `server_model_key`, `*.key`, etc. are excluded) and no plaintext secret columns (the schema stores only hashes/ciphertext). The key itself is never written into the backup or database.

```bash
# one-shot backup (from the server container or host)
bun run backup
# or inside compose:
docker compose exec agent-server bun run src/observability/backup.ts
# ops profile one-shot service (no port, agent-data rw + agent-files ro, reads .env):
docker compose --profile ops run --rm backup

# copy the newest .enc off the VPS to your encrypted off-site storage
```

Retention keeps the newest 14 daily backups plus up to 8 older weekly backups; older files are pruned automatically after each backup. Schedule the command daily (cron/systemd timer or Dokploy scheduled command) and copy `${DATA_DIR}/backups/*.enc` off the VPS. A backup without `BACKUP_ENCRYPTION_KEY` fails cleanly and increments `backup_failures_total`; restore with the wrong key or a corrupt file fails closed.

The compose `backup` service exists only under the `ops` profile (`profiles: ["ops"]`), has no `ports`/`expose`/Traefik labels and uses `network_mode: none`, `read_only: true`, tmpfs `/tmp`, dropped capabilities and `no-new-privileges`. It mounts `agent-data:/data` read-write (backup output and restore-test temp dirs) and `agent-files:/data/files` read-only, reads server config from `.env`, and uses `BACKUP_ENCRYPTION_KEY` or a mounted 0600 `BACKUP_ENCRYPTION_KEY_FILE` like `agent-server`; no extra server secrets are passed.

Pre-migration backups exist only encrypted (`data.db.bak.<timestamp>.enc`, 0600) when a backup key is configured; plaintext `data.db.bak.*` copies are never written. They remain outside the 14/8 backup retention and can be removed after the migration is verified.

## Restore and monthly restore test

Monthly restore test (restores into a temporary directory under `${DATA_DIR}/restore-tests`, verifies `PRAGMA integrity_check`, `schema_version`, every table's row count and sample data, then records the timestamp in `kv_state`, audit and metrics; all archived roots — files, watch, rooms, workspaces, monitors and browser-profiles — are restored and verified too):

```bash
# newest backup automatically, or pass --backup /data/backups/<file>.enc
bun run restore-test -- --backup /data/backups/backup-YYYYMMDDTHHMMSSmmmZ.enc
# or through the hardened ops service:
docker compose --profile ops run --rm backup \
  bun run src/observability/restore.ts -- --backup /data/backups/backup-YYYYMMDDTHHMMSSmmmZ.enc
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
| `oauth_states` | 1 day |
| `commands` | terminal (`done`/`failed`/`expired`) 30 days after `updated_at`; stale `pending` 30 days after `expires_at` |
| `command_acks` | 30 days after `acked_at` |
| `invites` | 1 day after `expires_at` (expired/used) |
| `share_links` | 30 days after `expires_at` or `revoked_at` |
| `app_data_snapshots` | 1 day after `expires_at` |
| `browser_sessions` | 30 days after inactive (`expired`/`revoked`) `updated_at` or `expires_at` (profile dirs removed) |
| `browser_input_grants` | 1 day after `expires_at` |
| `vault_fill_grants` | 1 day after `expires_at` |
| `library_shares` | 365 days after `updated_at` |

Live rows (pending/future commands and invites, unexpired links/snapshots/grants/active sessions, vault origin consents and pages without an expiry column) are never purged until their TTL/expiry or an explicit delete/revoke. The server starts the scheduler tick (30s), job dispatcher loop, daily retention loop and daily backup loop (when `BACKUP_ENCRYPTION_KEY` is configured) only when run as the server process (`bun run src/server/main.ts`); tests call the functions directly. Tables from later phases are skipped until they exist.

## Scheduler and jobs notes

- `tick(now)` claims `schedule_runs(schedule_id, slot)` before dispatch; a slot missed by more than 10 minutes runs once with a delay note; overlapping slots for the same schedule are skipped while a prior run is queued/running.
- Routine `location`: `server` dispatches on the server; `phone` is left to the phone (never dispatched by the server); `auto` chooses the phone when a non-revoked device's `last_seen` is within 60s, otherwise the server. Routine definitions mirror via `POST /v1/routines`, `DELETE /v1/routines/:id`, and sync push entity `routine`/`schedule`.
- Server model routines use only `SERVER_MODEL_KEY_FILE` (0600) against the configured provider; missing key or daily cap refuses with audit and a failed handoff, never a provider call. Usage rows (`kind='server_model'`, quantity 1 per call) are reserved atomically under `SERVER_MODEL_DAILY_LIMIT` and refill on the next UTC day.
- Completed routine jobs produce Phase A `entity=handoff` sync changes (`{jobId,ref,title,state,result,host,endedAt}`) and `command_result` changes for command jobs.
- `agent-host` internal endpoints (`/internal/run`, `/internal/cancel`) require HMAC (`x-agent-timestamp`, `x-agent-signature`) and accept the `HostJobRequest` envelope (`kind`, `workspaceId`, `userId`, `jobId`, `files`, `network`). Scripts are launched only through `bwrap` inside the sandbox: private mount/PID/user/net namespaces (`--unshare-all --die-with-parent --new-session`), read-only `/usr`, `/bin`, `/lib`, `/app` and Bun runtime, tmpfs `/tmp`, a writable per-job workspace at `/workspace`, and only declared job files read-only at `/data/files/<jobId>`; the server DB and other tenants' files are never mounted. The sandbox process environment contains only `PATH`, `LANG` and `SANDBOX_HTTP_PROXY`; direct network is unavailable and allowlisted egress goes through the host proxy policy. Missing `bwrap` fails closed with `host_sandbox_unavailable` (no unsandboxed fallback); path escapes/symlinks fail with `host_sandbox_violation`. Scripts get capped output and process-tree kill on timeout/cancel; HTTP worker enforces SSRF/redirect revalidation, timeout and 10 MB cap.
- Host worker boundary: library OCR/transcription/index embeddings (`library.ocr`, `library.transcribe`, `index`), meeting transcription (`meeting.transcribe`) and monitor/page jobs (`monitor.run`, `pageMonitor.run`) run only on `agent-host` through signed internal jobs; `agent-server` only orchestrates DB state and keeps API adapters server-side.
- Multipart uploads (`POST /v1/files`, `POST /v1/library/items`, `POST /v1/meetings/:id/notes`) stream through `src/files/multipart.ts` in bounded chunks into temp files, enforce total/file/part caps before writing past the limit, clean temp files in `finally`, and apply quota preconditions before streaming encryption of sensitive library originals.

## Operations

- Logs are one JSON object per line (`time`, `level`, `service`, `msg`, request fields); configured secret canaries are replaced with `[REDACTED]`.
- `GET /health` is liveness/readiness (`status`, `db`, `migrations`); it returns 503 when the DB or migration state is unhealthy.
- `GET /metrics` requires authentication: either a configured static `METRICS_TOKEN` (header `x-metrics-token` or Bearer) or a valid device bearer token; unauthenticated scrapes get 401. Public endpoints (`/v1/webhooks/:id` receive, `/v1/mail/inbound`, `/v1/oauth/callback`, `/v1/library/content/:token`) are IP rate limited; `X-Forwarded-For`/`X-Real-IP` are trusted only when the peer is in `TRUSTED_PROXY` (comma-separated IP/CIDR list, default loopback) so spoofed headers from direct clients are ignored.
- `agent-host` runs in a separate compose service, has no `env_file` or server secret variables, read-only root, tmpfs `/tmp`, dropped capabilities and `no-new-privileges`. Compose separates `agent-data` (server DB/key files, mounted only by `agent-server` at `/data` and by the `ops`-profile `backup` service for encrypted backup/restore-test) from `agent-host-data` (private host `/data`) and shares only `agent-files` at `/data/files` (writable for `agent-server`/`agent-host`, read-only for `backup`) so declared job inputs/outputs are visible without giving the host DB or other-tenant file access. The image installs `bubblewrap`; every host job that runs user code is sandboxed with `bwrap` and fails closed when it is unavailable. Retention (`runRetention`) cleans stale job workspaces, and backups include `/data/files`.
- `GET /v1/status` (authenticated) is app-facing: server version, queue counts, last job summary, DB/migrations health, backup/restore timestamps, `features` string states, boolean `capabilities` flags reflecting real config (`fcm`, `mail`, `mailInbound`, `browserSessions`, `browserStream`, `vaultFill`, `vaultPayment`, `cardIssuer`, `oauth`, `mcp`, `sentinels`, `meetings`, `rooms`, `serverModel`, `autoReview`, `backup`, `embeddings`, `apiTranscription`, `approvalLinks`, `registration`), and mail/browser/index/count metadata.
- Audit and usage records are persisted in `audit` and `usage`, redacted on log output.
- `agent-host` has no `ports:` mapping in `docker-compose.yml`; only `agent-server` carries Traefik `websecure` labels. Healthchecks poll `/health` inside each container.

## Policy, approvals, kill switch and activity

- Policies are versioned per user: `GET/PUT /v1/policies` with `{version, rules}`. `PUT` validates bounds, quiet hours (IANA timezone), limits caps (`money_cents`, `tokens`, `messages`, `jobs_per_day`) and approval TTL (60..86400s, default 900); a stale version returns `409`. Evaluation is most-specific-rule first (`tool+action` > `tool` > scoped target > global); unknown/external actions default to `ask` (deny on limits/quiet hours, fail closed on invalid policies).
- Approvals: `GET /v1/approvals`, `POST /v1/approvals/{id}/respond` (owner auth, `{decision:"approve"|"deny"}`) and the public decision page `GET/POST /a/{token}`. Tokens are `base64url(HMAC-SHA256(APPROVAL_HMAC_KEY, id|action_hash|exp|nonce))`; only the hash and nonce are stored. Secret-shaped action fields are redacted before storage/render. State changes are transactional and single-use (`consumeGrant`), with 403/410 responses and no side effects on tamper/expiry/reuse. The decision page sends `Cache-Control: no-store` and a strict CSP.
- Kill switch: `POST /v1/control/pause` and `/resume` with `{scope:"global"|"agent"|"routine"|"job", id?, reason?}`. Paused flags block scheduler ticks, queue claims, dispatcher execution and host worker starts; pausing cancels matching queued/running jobs through `agent-host` (process-tree kill). Audit events `control.paused`, `control.resumed`, `control.jobs_cancelled`.
- Activity: `GET /v1/activity?from=&to=` aggregates redacted actions/denials/costs/outputs and a weekly summary from audit/usage/jobs.
- Policy gate: `src/policy/gate.ts` runs before external effects (jobs, routines, webhooks, commands, monitors). `allow` still runs the separate fail-closed auto-review (`AUTO_REVIEW_KEY_FILE`, `AUTO_REVIEW_DAILY_LIMIT`) for external text output; timeout/error/invalid JSON/missing key returns `ask` or `deny`, never `allow`. Inputs are redacted before review; rules cannot disable the gate.

## Webhooks and inbound mail

- `POST /v1/webhooks` creates an endpoint and returns its secret once; secrets are encrypted at rest (AES-256-GCM using `GENERIC_SECRET_KEY` or derived key) and never listed/logged. `GET/PATCH/DELETE /v1/webhooks/{id}`, `POST /v1/webhooks/{id}/rotate` (or PATCH `{rotate:true}`). `POST /v1/webhooks/{id}` receives signed deliveries: headers `webhook-id`, `webhook-timestamp`, `webhook-signature: sha256=base64(HMAC-SHA256(secret, timestamp + "." + deliveryId + "." + rawBody))`, 5-minute window, 512 KiB body cap, 7-day receipt dedupe (202 first / 200 duplicate, no refire), optional `event_type` + JSON Pointer filters (<=128 chars per pointer), SSRF-checked outbound retries with exponential backoff.
- Accepted payloads are untrusted external data through the policy gate into a job/handoff (never raw instructions). Bodies >60,000 chars are saved under `${DATA_DIR}/files/...` with only a bounded preview in jobs/approvals.
- `POST /v1/mail/inbound` (no SMTP listener, no port 25): `MAIL_INBOUND_SECRET` required (503 otherwise), headers `x-mail-timestamp` + `x-mail-signature` (hex HMAC-SHA256 of `timestamp.rawBody`), 5-minute window, 1 MiB body cap, `message_id` dedupe per user, >60k body file+preview, payload marked untrusted external data. Mail transport adapters live in `src/mail/transport/`: inbound provider webhook adapter and HTTPS-443-only outbound relay (`MAIL_EGRESS_URL`, `MAIL_EGRESS_API_KEY_FILE`, `MAIL_EGRESS_FROM`, daily limit hook, idempotency key, DKIM/DMARC headers). Missing outbound config refuses clearly (`mail_egress_not_configured`).

## Monitors, commands, FCM, files, pages and vault

- Monitors: `GET/POST/PATCH/DELETE /v1/monitors` (+ `POST /v1/monitors/{id}/run`). Script monitors use the existing ESM contract (`WATCH_STATE` env; last stdout JSON line `{fire,message,state}`), and page monitors run the `goto/click/type/waitFor/text` DSL through the browser worker. Monitor script and page jobs are executed on the sandboxed host (`monitor.run`, `pageMonitor.run`); `agent-server` persists state JSON, handles timeout/invalid output without corrupting prior state, and on fire goes through the policy gate to a notification/handoff (never a direct model call). Kill-switch pauses are honored.
- Commands: `POST /v1/commands` (policy gated) writes `entity=command` sync change `{commandId,routineId,prompt,dueAt,payload,expiresAt}`; `POST /v1/commands/{id}/ack` accepts `{commandId,state:"done|failed|expired",result?,endedAt}`, is idempotent on retry and writes `command_result` changes. Expiry is checked on pull and ack.
- Optional FCM (HTTP v1): when a Firebase service-account JSON file (`FCM_SERVICE_ACCOUNT_FILE`, 0600) and project id (`FCM_PROJECT_ID`, defaulting to the service account `project_id`) are configured, command/sync/handoff mutations trigger a data-only `{message:{token,data:{type:"sync"}}}` wake through a cached RS256 OAuth2 access token (`FCM_TOKEN_URL`, default Google token endpoint; optional `FCM_ENDPOINT` override). Invalid/UNREGISTERED tokens are removed, failures never fail command/sync creation, and payload/secrets/private keys/JWTs are never sent or logged. Legacy `FCM_SERVER_KEY`/`FCM_SERVER_KEY_FILE` are rejected at startup. Unconfigured is a no-op. For an existing session, the current device updates its own registration token with `PUT /v1/devices/self/push-token` body `{pushToken}` (`null`/empty clears; trimmed non-empty <=4096; response `{ok:true,updated:true,hasToken}`; invalid tokens return 422 `invalid_push_token`; audit metadata `{hasToken}` only; raw token never logged/returned/audited). The legacy `PUT/PATCH /v1/devices/:id/push-token` route remains for compatibility. Schema column `devices.push_token` already exists in `001_foundation.sql` (no migration).
- Files: `POST /v1/files` (raw or multipart, <=500 MB), `GET /v1/files`, `GET /v1/files/{id}`, `GET /v1/files/{id}/content` (owner-only, `no-store`), `DELETE /v1/files/{id}`. Layout `${DATA_DIR}/files/<user>/<id>/<name>`, sha256 dedupe within user, 5 GB/user quota (413), path traversal rejection, temp+fsync+rename writes, refcount/blob cleanup, no content logs.
- Private pages/share links: `POST/GET/DELETE /v1/pages`, `POST/GET/DELETE /v1/shares`, `POST /v1/shares/{id}/revoke`, public `GET /p/{token}` with rate limiting, 32-byte token shown once (hash stored), configurable TTL (`SHARE_LINK_TTL_SECONDS`, default 7 days), expired/revoked 410, unknown 404, escaped markdown/HTML, `Cache-Control: no-store` and strict CSP. Tokens in `/a/` and `/p/` URLs are redacted from logs/metrics.
- Vault envelope: `GET/POST /v1/vault/items`, `GET/DELETE /v1/vault/items/{id}` store only `{id,label,origin,ciphertext,nonce,algorithm,createdAt}` metadata/ciphertext; plaintext/secret-shaped fields (`password`, `value`, `code`, `cvv`, `pan`, ...) are rejected with 422, owner isolation is enforced, logs/audit carry ids only, backups contain ciphertext only, and the server never decrypts.

## Browser worker and image notes

- The internal host supports `kind:"browser"` jobs via `src/host/workers/browser.ts`: system Chromium headless is spawned with `Bun.spawn`, driven over native CDP (loopback-only remote debugging, no public port, one page context, limits 120s / 1 GB / 1 context), with output confined to the job workspace `output/` directory. Every navigation is checked by the SSRF guard (`src/security/ssrf.ts`: only http(s), ports 80/443 unless explicitly allowed, no userinfo, private/loopback/link-local/metadata/multicast IPv4+IPv6, DNS resolution checks and redirect revalidation). No Playwright or other npm dependency is used.
- The Docker image installs Chromium as a system binary (`CHROMIUM_BIN=/usr/bin/chromium`). Verify inside the image or host with `chromium --version` (or set `CHROMIUM_BIN` to your binary); if Chromium is unavailable browser jobs fail clearly with `chromium_unavailable` while all other workers keep working.
- Sensitive at-rest fields are encrypted with AES-256-GCM AAD-bound crypto helpers (migration `012_sensitive_encryption.sql`): mail message/draft bodies, inbound raw/preview/large body files, subscription amounts/currency/price history, and meeting summaries/extractions (suggestions/transcripts were already ciphertext). Retention purges associated files/blobs/derivatives (job and room workspaces, mail attachments/inbound files, watch snapshots, meeting media per `retention_days`, guardian derivatives) and delete/forget paths remove sync/handoff/notification derivatives while preserving deleted tombstones.
- Migrations now include `003_policy.sql` through `016_library_upload_idempotency.sql` (including 013 approval decided_by, 014 room agent budget, 015 sync idempotency/dedupe + token cleanup, 016 library upload Idempotency-Key replay/conflict responses); all are additive and checksummed as before.

## Rev 2 capabilities (F8-F12)

- **Mail (F8.1-F8.2):** `GET/PUT /v1/mail/identity`, `GET /v1/mail/threads[/{id}]`, `DELETE /v1/mail/threads/{id}`, `POST/GET /v1/mail/drafts`, `POST /v1/mail/send`. Inbound `/v1/mail/inbound` still HMAC-gated and now also threads messages (`unique(user_id,message_id)`), flags verified owners vs external untrusted mail, and imports attachments to the library. Drafts never send; reply-all expands and returns all recipients; send requires policy gate + approval/auto-review fail-closed (grant-bound, single-use), daily limit, idempotency key and DKIM relay through the existing outbound adapter; assistant disclosure is configurable from the identity and appended when enabled; bodies are never logged. Attachments imported into the library pass through the `library.save` policy gate. Deleting a thread purges bodies, attachments, library derivatives and share links; retention 180d.
- **Library (F8.3-F8.4):** `POST/GET /v1/library/items`, `GET/DELETE /v1/library/items/{id}`, `GET /v1/library/search?q=&mode=hybrid`, `POST /v1/library/items/{id}/share`, `DELETE /v1/library/shares/{tokenHash}`, public `GET /v1/library/content/{token}`, `GET /v1/library/usage|retention`, `POST /v1/library/purge-by-origin`. Uploads (streaming multipart or JSON/fileId; temp files cleaned in `finally`) dedupe by sha256, 5 GB quota, 500 MB/file, chunk ~800 tokens, local deterministic embeddings via the sandboxed host (`index`) or API embeddings adapter in `agent-server`, OCR/transcription via host workers (`library.ocr`, `library.transcribe`; fakes in tests), sensitive content encrypted at rest (streaming AES-256-GCM for uploaded originals + encrypted chunks/derivatives, FTS empty for sensitive; search decrypts in code), hybrid BM25+cosine top-K<=20 excerpts/citations, share TTL/revoke, delete purges original file/chunks/FTS/embeddings/derivatives/share tokens with `pendingDelete` retry semantics.
- **Guardian (F8.5-F8.6):** `POST /v1/guardian/extract`, `GET /v1/receipts[/{id}]`, `POST /v1/receipts/{id}/confirm`, `GET/POST/PATCH /v1/subscriptions`, `GET /v1/obligations`, `POST /v1/obligations/{id}/ack|snooze`, `POST /v1/obligations/reminders/dispatch`, `GET /v1/guardian/forecast`, cancel/dispute routes. Extraction uses regex with an optional injectable LLM model client fallback (low-confidence extraction creates a confirmation command), records source+confidence, and posts nothing until confirm (idempotent); encrypted merchant/financial payloads, price history upsert, deterministic SQL monthly forecast by currency, reminders via handoff/card, cancel/dispute only enqueues a browser job after policy + approval; no bank module/route; forget purges derived; 24m retention.
- **Browser sessions & takeover (F9.1-F9.2):** `GET/POST/DELETE /v1/browser/sessions`, profile endpoint (encrypted at rest with the strict dedicated `BROWSER_PROFILE_KEY_FILE`; plaintext env refused, missing key fails closed, never returned/logged), `BROWSER_MAX_SESSIONS` eviction, inactivity TTL wipes profile, allowlist/SSRF, `browser_session_summary` sync entity, `POST /v1/browser/jobs` reusing the browser action contract. WSS `GET /v1/browser/sessions/{id}/stream` (Bearer Authorization header only; query tokens are not accepted) read-only default, frame/size/resolution/rate/idle limits; internal host HMAC persistent stream endpoints `/internal/browser/stream/{open,frame,input,close}` drive `HostStreamBridge` (encrypted profile load/save/wipe, ~2 fps JPEG frames <=256 KiB and <=1920x1080, `input_ack` only after host accepts, revoke/DELETE closes stream and wipes profile); `POST .../takeover` approval-gated + pauses agent via kill switch, short input grant bound user/device/session, `POST .../release` revokes grant and resumes; input rejected without/after release/expired; revoke closes streams; metrics for takeover duration. Shared snapshot/diff/stale-ref/dialog contract (`src/browser/snapshot.ts`, host snapshot/dialog jobs), strict dedicated `BROWSER_PROFILE_KEY_FILE`, and profile export/save on stream idle/closeAll/stop are included.
- **OAuth & MCP hub (F9.3-F9.4):** `POST /v1/oauth/connections/start` signed single-use state + PKCE (hash stored, encrypted verifier), public `GET /v1/oauth/callback` HTTPS exchange, tokens encrypted at rest, `GET /v1/connections` masks, `DELETE /v1/connections/{id}` calls provider revoke + deletes, job-only refresh/access helper never exposed over HTTP/logs. `GET/POST /v1/mcp/clients`, `POST .../tokens` issues an opaque token stored hash-only (no plaintext prefix persisted or returned), `GET/DELETE /v1/mcp/tokens`, `DELETE /v1/mcp/clients/{id}`, `POST /v1/mcp` Streamable HTTP JSON-RPC `initialize`/`tools/list`/`tools/call` with Bearer token, scoped `read:*`/`write:*`/`run:*`, rate limit, curated catalog excluding vault/system/shell/files/secrets/phone tools, app-data via command queue/explicit snapshot expiry, writes policy-gated, `mcp_requests` audit 30d, revoke immediate; dynamic OAuth clients deferred.
- **Sentinels & meetings (F10.1-F10.4):** `GET/POST /v1/watch-topics`, `GET/PATCH/DELETE /{id}`, `POST /{id}/pause|resume|collect|run`, `GET /{id}/evidence`. Read-only HTTP/RSS/browser collection without model, snapshots under `${DATA_DIR}/watch/<topic>/snapshots`, sha256 dedupe `unique(topic_id,dedupe_key)` 90d, SSRF/robots, pause/budget/frequency/quiet-hours, semantic diff/noise silence, citations mandatory (source/url/time/sha256/digest) on gated handoff/card/notification, cost tracked per sentinel; delete purges files/DB/sync. Meetings CRUD (`/v1/meetings`), `brief/prepare` cited from app-data snapshots/commands + mail/library/sentinel, no bot/join/auto-record fields/routes, notes streaming multipart/JSON (default 2 GiB `MEETING_MAX_BYTES`) requires `consent=true` (stores consent_at), transcription via sandboxed host (`meeting.transcribe`; local Whisper/ffmpeg or API adapter configured on the host, fakes in tests), redaction before any model call, extracted decisions/commitments/questions + stored-only suggestions/followup draft, searchable transcript/summary, delete transcript purges media/transcript/chunks/embeddings/suggestions, 30d configurable retention. Meeting event create/update within 7 days enqueues an idempotent calendar-aware brief; browser-source sentinel collection is validated.
- **Rooms (F11.1-F11.2):** `/v1/rooms/*` CRUD/agents/tasks/messages/files/pause/resume/cancel/close. Owner-only, hard 3-4 agent cap (5th rejected), scope/budget/instruction changes approval-gated, single-owner tasks, append-only messages with specialists restricted to the room channel, isolated `${DATA_DIR}/rooms/<room>/<agent>` + `/shared` dirs with traversal guards, shared files sha256+library, isolated memory namespaces, 90d message retention, `room_summary` sync. `runRoomTurn` with model provider: leader decomposes/assigns unique owners, specialists execute room-only, leader reviews/responds via handoff, shared files to library, cost/usage caps per room/agent block next turn, pause/cancel aborts active runs + cancels room jobs through dispatcher/host kill tree, scope expansion attempts suppressed, prompt injection cannot alter roles/policy. `room.turn` runs through the policy gate (allow/ask/deny fail-closed, approvals) and per-agent `budget_cents`/model are enforced.
- **Vault fill & payments (F12.1-F12.2):** `GET/POST/DELETE /v1/vault/items` unchanged ciphertext-only envelope; `POST /v1/vault/fill` creates grant bound to user/device/browser session/origin/selector with `ttlSeconds<=120`, requires phone biometric + explicit consent, `POST /v1/vault/fill/{grantId}/deliver|secret|complete` relays ephemeral secret/TOTP/passkey code in memory to host HMAC `/internal/vault/fill` -> browser engine `type` -> buffer zeroed in finally; never persisted/logged/audited/backed up; response only `{filled:boolean}` (+ error code); single-use replay/revoke/expiry/binding mismatch denied; TOTP code only phone-supplied. `POST /v1/vault/payment-request` without `CARD_ISSUER_PARTNER` returns manual private-form descriptor (merchant/value/currency/total, approval required) and rejects card PAN/CVV fields; no PAN/CVV columns/routes; configured partner adapter is disabled/throws `partner_not_configured` unless a fake/registered adapter is injected, enforcing single-use payment token, ceiling, merchant, currency and approved approval; vault backup/log canary clean. `vault.fill` passes through the policy gate with hash-bound approvals; client biometric/consent booleans cannot override deny/ask; engine failures return safe `vault_fill_failed` without message passthrough.
- **Operations:** extend retention map with mail drafts (180d), meeting transcripts/chunks/suggestions (30d), oauth states/vault grants (1d), library shares (365d), meeting custom purge hook; `/metrics` includes new counters; `/v1/status` reports configured features and table counts. Host supports PDF-first OCR (`pdftotext`, scanned fallback `pdftoppm`+`tesseract`, capped pages), local Whisper only after `ffmpeg` 16 kHz mono WAV conversion (or API adapter), `index`, `/internal/vault/fill`, `/internal/browser/stream/*` and the existing browser worker; `/health` returns only tool readiness booleans (`ffmpeg`, `tesseract`, `pdftotext`, `pdftoppm`, `whisper`) and `/v1/status` reports nested readiness for `fcm`, `ocr`, `transcribe` and `browserStream`. `agent-host` compose receives the OCR/transcription/browser-stream env overrides (`OCR_BIN`, `PDFTOTEXT_BIN`, `PDFTOPPM_BIN`, `FFMPEG_BIN`, `WHISPER_BIN`, `TRANSCRIBE_*`, `BROWSER_MAX_STREAMS`, `BROWSER_STREAM_FPS`); mount/bake a Whisper binary at `WHISPER_BIN` (or configure the API adapter) before relying on local Whisper. Tests use fakes/fixture engines because Chromium/ffmpeg/Whisper are system binaries not installed in CI; wire real OAuth/mail/payment/LLM providers via `.env` placeholders. Every host worker (script, HTTP, browser, page monitor, OCR, transcription, index embedding, vault fill and persistent browser streams) runs inside a fail-closed `bwrap` sandbox with no DB/data-root mount, only staged `/data/files/<jobId>` read-only, private workspace, per-job allowlisted HTTP CONNECT proxy with DNS-pinned upstream resolution and no unsandboxed fallback (`host_sandbox_unavailable` when bwrap is unavailable); secrets pass only via config/stdin, never argv/logs. All outbound SSRF callers use `pinnedFetch` DNS pinning; outbound webhook events are durable retry jobs; backups cover all data roots; uploads stream multipart; MCP tokens are hash-only; the client library queue handles FILE and JSON items. Test suite: 352 pass across 78 files; real Chromium/ffmpeg/Whisper/Tesseract/Docker/OAuth/FCM providers remain environment checks.
- **`BROWSER_PROFILE_KEY_FILE`:** strict dedicated AES-256-GCM key for browser-session and host browser-stream profiles. Plain `BROWSER_PROFILE_KEY` is refused; missing/invalid keys fail closed (`browser_profile_key_unavailable`/`profile_key_unavailable`). Rotating makes existing profiles unreadable: stop both `agent-server` and `agent-host`, replace the file, restart both, and recreate/wipe browser sessions as needed.
