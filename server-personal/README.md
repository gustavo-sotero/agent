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

Retention keeps the newest 14 daily backups plus up to 8 older weekly backups; older files are pruned automatically after each backup. Schedule the command daily (cron/systemd timer or Dokploy scheduled command) and copy `${DATA_DIR}/backups/*.enc` off the VPS. A backup without `BACKUP_ENCRYPTION_KEY` fails cleanly and increments `backup_failures_total`; restore with the wrong key or a corrupt file fails closed.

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

The server starts the scheduler tick (30s), job dispatcher loop, daily retention loop and daily backup loop (when `BACKUP_ENCRYPTION_KEY` is configured) only when run as the server process (`bun run src/server/main.ts`); tests call the functions directly. Tables from later phases are skipped until they exist.

## Scheduler and jobs notes

- `tick(now)` claims `schedule_runs(schedule_id, slot)` before dispatch; a slot missed by more than 10 minutes runs once with a delay note; overlapping slots for the same schedule are skipped while a prior run is queued/running.
- Routine `location`: `server` dispatches on the server; `phone` is left to the phone (never dispatched by the server); `auto` chooses the phone when a non-revoked device's `last_seen` is within 60s, otherwise the server. Routine definitions mirror via `POST /v1/routines`, `DELETE /v1/routines/:id`, and sync push entity `routine`/`schedule`.
- Server model routines use only `SERVER_MODEL_KEY_FILE` (0600) against the configured provider; missing key or daily cap refuses with audit and a failed handoff, never a provider call. Usage rows (`kind='server_model'`, quantity 1 per call) are reserved atomically under `SERVER_MODEL_DAILY_LIMIT` and refill on the next UTC day.
- Completed routine jobs produce Phase A `entity=handoff` sync changes (`{jobId,ref,title,state,result,host,endedAt}`) and `command_result` changes for command jobs.
- `agent-host` internal endpoints (`/internal/run`, `/internal/cancel`) require HMAC (`x-agent-timestamp`, `x-agent-signature`). Scripts get an env allowlist, isolated `/data/workspaces/<jobId>`, capped output, network fetch allowlist and process-tree kill on timeout/cancel; HTTP worker enforces SSRF/redirect revalidation, timeout and 10 MB cap.

## Operations

- Logs are one JSON object per line (`time`, `level`, `service`, `msg`, request fields); configured secret canaries are replaced with `[REDACTED]`.
- `GET /health` is liveness/readiness (`status`, `db`, `migrations`); it returns 503 when the DB or migration state is unhealthy.
- `GET /metrics` renders Prometheus text: HTTP/sync/jobs/scheduler/model/backup/retention counters, plus gauges for queue depth, oldest queued age, DB/WAL size, last backup/restore timestamp and last job timestamp. No user content or secret labels.
- `GET /v1/status` (authenticated) is app-facing: server version, queue counts, last job summary, DB/migrations health, backup/restore timestamps and mail/browser/index placeholders.
- Audit and usage records are persisted in `audit` and `usage`, redacted on log output.
- `agent-host` has no `ports:` mapping in `docker-compose.yml`; only `agent-server` carries Traefik `websecure` labels. Healthchecks poll `/health` inside each container.
