-- Vault fill grants, origin consent metadata and issuer adapter consumption tracking.

CREATE TABLE vault_fill_grants (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL,
  browser_session_id TEXT NOT NULL,
  origin TEXT NOT NULL,
  selector TEXT NOT NULL,
  ttl_seconds INTEGER NOT NULL,
  kind TEXT NOT NULL DEFAULT 'login',
  approval_id TEXT,
  biometric_at TEXT NOT NULL,
  consent_at TEXT NOT NULL,
  state TEXT NOT NULL DEFAULT 'approved',
  filled INTEGER,
  error_code TEXT,
  expires_at TEXT NOT NULL,
  consumed_at TEXT,
  revoked_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_vault_fill_grants_user ON vault_fill_grants(user_id, created_at);
CREATE INDEX idx_vault_fill_grants_expires ON vault_fill_grants(state, expires_at);

CREATE TABLE vault_origin_consents (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  origin TEXT NOT NULL,
  consented_at TEXT NOT NULL,
  PRIMARY KEY (user_id, origin)
);

CREATE TABLE vault_issuer_consumed (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL
);
