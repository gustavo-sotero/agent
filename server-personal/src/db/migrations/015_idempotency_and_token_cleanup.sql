-- Sync push idempotency and MCP display prefix cleanup.
-- Additive: existing rows get deterministic per-row dedupe keys; new pushes store
-- their caller dedupe key (or the deterministic fallback) and replay without new seq.

ALTER TABLE sync_changes ADD COLUMN dedupe_key TEXT;

UPDATE sync_changes
SET dedupe_key = 'row:' || seq
WHERE dedupe_key IS NULL;

CREATE UNIQUE INDEX idx_sync_changes_dedupe
  ON sync_changes(user_id, entity, dedupe_key)
  WHERE dedupe_key IS NOT NULL;

CREATE TABLE sync_push_idempotency (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  idempotency_key TEXT NOT NULL,
  payload_hash TEXT NOT NULL,
  response_json TEXT NOT NULL,
  created_at TEXT NOT NULL,
  UNIQUE(user_id, idempotency_key)
);
CREATE INDEX idx_sync_push_idempotency_created ON sync_push_idempotency(created_at);

-- MCP client credentials are stored as SHA-256 hashes only; clear legacy prefixes.
UPDATE mcp_tokens SET token_prefix = NULL WHERE token_prefix IS NOT NULL;
