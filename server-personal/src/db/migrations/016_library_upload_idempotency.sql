-- Library upload idempotency: replay the first response for the same user/key/payload,
-- reject a key reused with a different payload. Additive only.
CREATE TABLE library_upload_idempotency (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  idempotency_key TEXT NOT NULL,
  payload_hash TEXT NOT NULL,
  status_code INTEGER NOT NULL,
  response_json TEXT NOT NULL,
  created_at TEXT NOT NULL,
  UNIQUE(user_id, idempotency_key)
);
CREATE INDEX idx_library_upload_idempotency_created ON library_upload_idempotency(created_at);
