-- Webhook verification columns, commands, inbound mail, files metadata, pages, share links and vault envelope.

ALTER TABLE webhooks ADD COLUMN secret_ciphertext TEXT;
ALTER TABLE webhooks ADD COLUMN secret_iv TEXT;
ALTER TABLE webhooks ADD COLUMN secret_tag TEXT;
ALTER TABLE webhooks ADD COLUMN filter_json TEXT;
ALTER TABLE webhooks ADD COLUMN disabled_at TEXT;
ALTER TABLE webhooks ADD COLUMN rotated_at TEXT;
ALTER TABLE webhooks ADD COLUMN destination_url TEXT;

ALTER TABLE files ADD COLUMN deleted_at TEXT;
ALTER TABLE files ADD COLUMN storage_key TEXT;

CREATE TABLE commands (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  command_id TEXT NOT NULL,
  routine_id TEXT,
  prompt TEXT,
  due_at TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  payload_json TEXT NOT NULL,
  state TEXT NOT NULL DEFAULT 'pending',
  ack_state TEXT,
  result TEXT,
  ended_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(user_id, command_id)
);
CREATE INDEX idx_commands_user ON commands(user_id, created_at);

CREATE TABLE command_acks (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  command_id TEXT NOT NULL,
  state TEXT NOT NULL,
  result TEXT,
  ended_at TEXT,
  acked_at TEXT NOT NULL,
  PRIMARY KEY (user_id, command_id)
);

CREATE TABLE mail_inbound_messages (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  message_id TEXT NOT NULL,
  from_addr TEXT,
  to_addr TEXT,
  subject TEXT,
  body_preview TEXT,
  body_file TEXT,
  body_chars INTEGER NOT NULL DEFAULT 0,
  raw_json TEXT NOT NULL,
  untrusted INTEGER NOT NULL DEFAULT 1,
  created_at TEXT NOT NULL,
  UNIQUE(user_id, message_id)
);
CREATE INDEX idx_mail_inbound_user ON mail_inbound_messages(user_id, created_at);

CREATE TABLE pages (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  markdown TEXT NOT NULL,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_pages_user ON pages(user_id);

CREATE TABLE share_links (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  file_id TEXT,
  kind TEXT NOT NULL DEFAULT 'page',
  title TEXT,
  content TEXT,
  share_token_hash TEXT NOT NULL UNIQUE,
  expires_at TEXT,
  revoked_at TEXT,
  views INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_share_links_user ON share_links(user_id);

CREATE TABLE vault_items (
  id TEXT NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  label TEXT NOT NULL DEFAULT '',
  origin TEXT NOT NULL DEFAULT '',
  ciphertext TEXT NOT NULL,
  nonce TEXT NOT NULL,
  algorithm TEXT NOT NULL,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  PRIMARY KEY (user_id, id)
);
CREATE INDEX idx_vault_items_user ON vault_items(user_id);
