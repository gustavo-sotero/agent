-- Policy documents, approvals and kill-switch flags (additive).

CREATE TABLE policies (
  user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  version INTEGER NOT NULL,
  rules_json TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE approvals (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  tool TEXT NOT NULL,
  action TEXT NOT NULL,
  scope TEXT,
  action_json TEXT NOT NULL,
  action_hash TEXT NOT NULL,
  state TEXT NOT NULL,
  token_hash TEXT NOT NULL UNIQUE,
  nonce TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  decided_at TEXT,
  decision TEXT,
  consumed_at TEXT,
  on_timeout TEXT NOT NULL DEFAULT 'deny',
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_approvals_user_state ON approvals(user_id, state);
CREATE INDEX idx_approvals_expires ON approvals(state, expires_at);

CREATE TABLE user_flags (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  scope TEXT NOT NULL,
  target_id TEXT NOT NULL DEFAULT '*',
  paused INTEGER NOT NULL DEFAULT 0,
  paused_at TEXT,
  reason TEXT,
  updated_at TEXT NOT NULL,
  PRIMARY KEY (user_id, scope, target_id)
);
CREATE INDEX idx_user_flags_paused ON user_flags(paused, scope);
