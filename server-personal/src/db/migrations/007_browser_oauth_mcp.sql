-- Persistent browser sessions, OAuth connections, MCP hub and app data snapshots.

CREATE TABLE browser_sessions (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  site TEXT NOT NULL,
  origin TEXT NOT NULL,
  profile_name TEXT,
  status TEXT NOT NULL DEFAULT 'active',
  ttl_seconds INTEGER NOT NULL DEFAULT 3600,
  last_used_at TEXT,
  expires_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_browser_sessions_user ON browser_sessions(user_id, status);
CREATE INDEX idx_browser_sessions_expires ON browser_sessions(status, expires_at);

CREATE TABLE browser_profiles (
  session_id TEXT PRIMARY KEY REFERENCES browser_sessions(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  ciphertext TEXT NOT NULL,
  nonce TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE browser_input_grants (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL,
  session_id TEXT NOT NULL REFERENCES browser_sessions(id) ON DELETE CASCADE,
  approval_id TEXT,
  state TEXT NOT NULL DEFAULT 'active',
  expires_at TEXT NOT NULL,
  released_at TEXT,
  revoked_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_browser_input_grants_session ON browser_input_grants(session_id, state);

CREATE TABLE oauth_states (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL,
  state_hash TEXT NOT NULL UNIQUE,
  verifier_ciphertext TEXT NOT NULL,
  redirect_uri TEXT NOT NULL,
  scopes_json TEXT NOT NULL DEFAULT '[]',
  expires_at TEXT NOT NULL,
  used_at TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_oauth_states_expires ON oauth_states(expires_at);

CREATE TABLE connections (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL,
  label TEXT,
  scopes_json TEXT NOT NULL DEFAULT '[]',
  access_ciphertext TEXT,
  refresh_ciphertext TEXT,
  token_nonce TEXT,
  token_type TEXT,
  expires_at TEXT,
  status TEXT NOT NULL DEFAULT 'connected',
  provider_account_id TEXT,
  last_refreshed_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_connections_user ON connections(user_id, provider);

CREATE TABLE mcp_clients (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  scopes_json TEXT NOT NULL DEFAULT '["read:*"]',
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  revoked_at TEXT
);
CREATE INDEX idx_mcp_clients_user ON mcp_clients(user_id);

CREATE TABLE mcp_tokens (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  client_id TEXT NOT NULL REFERENCES mcp_clients(id) ON DELETE CASCADE,
  label TEXT,
  token_hash TEXT NOT NULL UNIQUE,
  token_prefix TEXT,
  scopes_json TEXT NOT NULL DEFAULT '["read:*"]',
  last_used_at TEXT,
  revoked_at TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_mcp_tokens_client ON mcp_tokens(client_id);
CREATE INDEX idx_mcp_tokens_user ON mcp_tokens(user_id);

CREATE TABLE mcp_requests (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id TEXT,
  client_id TEXT,
  token_id TEXT,
  method TEXT NOT NULL,
  tool_name TEXT,
  required_scope TEXT,
  decision TEXT,
  status TEXT NOT NULL,
  error_code TEXT,
  duration_ms INTEGER,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_mcp_requests_user_time ON mcp_requests(user_id, created_at);

CREATE TABLE app_data_snapshots (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  payload_json TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_app_data_snapshots_user_kind ON app_data_snapshots(user_id, kind, expires_at);
