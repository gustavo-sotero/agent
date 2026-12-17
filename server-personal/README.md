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

Migrations are numbered SQL files in `src/db/migrations/` (`001_foundation.sql`, ...). `runMigrations(db, {dbPath})`:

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

## Backup

The whole state lives in `${DATA_DIR}` (`data.db`, plus `data.db-wal`/`data.db-shm` while running, and `files/`). Before copying a live database, checkpoint or stop the container, or use SQLite's online backup:

```bash
sqlite3 /data/data.db ".backup '/backup/data-$(date +%Y%m%dT%H%M%S).db'"
# or copy after stopping:
docker compose stop agent-server
cp -a /data/data.db* /data/files /backup/
docker compose start agent-server
```

Existing backups are encrypted off-VPS in a later phase; pre-migration `.bak.*` files sit next to `data.db` and inherit your volume backups.

## Restore

```bash
docker compose stop agent-server agent-host
cp /backup/data-YYYYMMDDTHHMMSS.db /data/data.db
rm -f /data/data.db-wal /data/data.db-shm
docker compose start agent-server agent-host
curl -fsS http://127.0.0.1:8080/health
```

## Operations

- Logs are one JSON object per line (`time`, `level`, `service`, `msg`, request fields); configured secret canaries are replaced with `[REDACTED]`.
- `GET /health` is liveness/readiness (`status`, `db`, `migrations`); it returns 503 when the DB or migration state is unhealthy.
- Prometheus text metrics are rendered by `Metrics.render()` (`http_requests_total`, `http_last_duration_ms`, ...).
- Audit and usage records are persisted in `audit` and `usage`.
- `agent-host` has no `ports:` mapping in `docker-compose.yml`; only `agent-server` carries Traefik `websecure` labels. Healthchecks poll `/health` inside each container.
