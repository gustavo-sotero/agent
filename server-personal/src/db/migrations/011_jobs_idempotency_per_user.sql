-- Scope job idempotency keys per account. The original global UNIQUE let one user's key
-- collide with (and reveal) another user's job. Rebuild the table to replace the constraint.
CREATE TABLE jobs_new (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  idempotency_key TEXT NOT NULL,
  state TEXT NOT NULL,
  payload TEXT,
  result TEXT,
  attempts INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  started_at TEXT,
  ended_at TEXT,
  error TEXT,
  not_before TEXT,
  heartbeat_at TEXT,
  dead_letter INTEGER NOT NULL DEFAULT 0,
  max_attempts INTEGER NOT NULL DEFAULT 3,
  UNIQUE(user_id, idempotency_key)
);
INSERT INTO jobs_new (id, user_id, kind, idempotency_key, state, payload, result, attempts, created_at, updated_at,
  started_at, ended_at, error, not_before, heartbeat_at, dead_letter, max_attempts)
SELECT id, user_id, kind, idempotency_key, state, payload, result, attempts, created_at, updated_at,
  started_at, ended_at, error, not_before, heartbeat_at, dead_letter, max_attempts
FROM jobs;
DROP TABLE jobs;
ALTER TABLE jobs_new RENAME TO jobs;
CREATE INDEX idx_jobs_user_state ON jobs(user_id, state);
CREATE INDEX idx_jobs_state_not_before ON jobs(state, not_before);
CREATE INDEX idx_jobs_heartbeat ON jobs(state, heartbeat_at);
CREATE INDEX idx_jobs_user_created ON jobs(user_id, created_at);
