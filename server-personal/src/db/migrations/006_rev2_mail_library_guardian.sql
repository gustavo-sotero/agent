-- Revision 2 mail, library and guardian tables (additive).

CREATE TABLE mail_identities (
  user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  address TEXT,
  aliases_json TEXT NOT NULL DEFAULT '[]',
  context TEXT,
  verified_owners_json TEXT NOT NULL DEFAULT '[]',
  daily_limit INTEGER NOT NULL DEFAULT 50,
  assistant_disclosure INTEGER NOT NULL DEFAULT 1,
  enabled INTEGER NOT NULL DEFAULT 1,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE mail_owners (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  address TEXT NOT NULL,
  created_at TEXT NOT NULL,
  UNIQUE(user_id, address)
);
CREATE INDEX idx_mail_owners_user ON mail_owners(user_id);

CREATE TABLE mail_aliases (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  alias TEXT NOT NULL,
  context TEXT,
  created_at TEXT NOT NULL,
  UNIQUE(user_id, alias)
);
CREATE INDEX idx_mail_aliases_user ON mail_aliases(user_id);

CREATE TABLE mail_threads (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  subject TEXT NOT NULL DEFAULT '',
  label TEXT NOT NULL DEFAULT 'general',
  owner_only INTEGER NOT NULL DEFAULT 0,
  message_count INTEGER NOT NULL DEFAULT 0,
  last_message_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_mail_threads_user ON mail_threads(user_id, last_message_at);

CREATE TABLE mail_messages (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  thread_id TEXT NOT NULL REFERENCES mail_threads(id) ON DELETE CASCADE,
  message_id TEXT NOT NULL,
  direction TEXT NOT NULL DEFAULT 'inbound',
  from_addr TEXT,
  to_json TEXT NOT NULL DEFAULT '[]',
  cc_json TEXT NOT NULL DEFAULT '[]',
  bcc_json TEXT NOT NULL DEFAULT '[]',
  subject TEXT NOT NULL DEFAULT '',
  body_text TEXT,
  attachments_json TEXT NOT NULL DEFAULT '[]',
  references_json TEXT NOT NULL DEFAULT '[]',
  in_reply_to TEXT,
  headers_json TEXT NOT NULL DEFAULT '{}',
  untrusted INTEGER NOT NULL DEFAULT 1,
  owner_flag INTEGER NOT NULL DEFAULT 0,
  sent_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(user_id, message_id)
);
CREATE INDEX idx_mail_messages_thread ON mail_messages(user_id, thread_id, created_at);
CREATE INDEX idx_mail_messages_created ON mail_messages(created_at);

CREATE TABLE mail_drafts (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  thread_id TEXT,
  in_reply_to TEXT,
  to_json TEXT NOT NULL DEFAULT '[]',
  cc_json TEXT NOT NULL DEFAULT '[]',
  bcc_json TEXT NOT NULL DEFAULT '[]',
  subject TEXT NOT NULL DEFAULT '',
  body_text TEXT NOT NULL DEFAULT '',
  assistant_disclosure INTEGER NOT NULL DEFAULT 1,
  idempotency_key TEXT,
  state TEXT NOT NULL DEFAULT 'draft',
  sent_message_id TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_mail_drafts_user ON mail_drafts(user_id, created_at);
CREATE UNIQUE INDEX idx_mail_drafts_idem ON mail_drafts(user_id, idempotency_key) WHERE idempotency_key IS NOT NULL;

CREATE TABLE library_items (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL DEFAULT '',
  origin TEXT NOT NULL DEFAULT 'upload',
  mime TEXT,
  size_bytes INTEGER NOT NULL DEFAULT 0,
  sha256 TEXT NOT NULL,
  file_id TEXT,
  sensitive INTEGER NOT NULL DEFAULT 0,
  encrypted INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'pending',
  error TEXT,
  retries INTEGER NOT NULL DEFAULT 0,
  chunks_count INTEGER NOT NULL DEFAULT 0,
  engine TEXT,
  pending_delete INTEGER NOT NULL DEFAULT 0,
  deleted_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(user_id, sha256)
);
CREATE INDEX idx_library_items_user ON library_items(user_id, created_at);
CREATE INDEX idx_library_items_origin ON library_items(user_id, origin);

CREATE TABLE library_chunks (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  item_id TEXT NOT NULL REFERENCES library_items(id) ON DELETE CASCADE,
  chunk_index INTEGER NOT NULL,
  text TEXT,
  text_ciphertext TEXT,
  text_nonce TEXT,
  token_count INTEGER NOT NULL DEFAULT 0,
  embedding BLOB,
  embedding_engine TEXT,
  source_location TEXT,
  created_at TEXT NOT NULL,
  UNIQUE(item_id, chunk_index)
);
CREATE INDEX idx_library_chunks_item ON library_chunks(item_id, chunk_index);

CREATE VIRTUAL TABLE library_chunks_fts USING fts5(
  text,
  chunk_id UNINDEXED,
  item_id UNINDEXED,
  tokenize = 'unicode61'
);

CREATE TABLE library_derivatives (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  item_id TEXT NOT NULL REFERENCES library_items(id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  content TEXT,
  content_ciphertext TEXT,
  content_nonce TEXT,
  meta_json TEXT NOT NULL DEFAULT '{}',
  created_at TEXT NOT NULL
);
CREATE INDEX idx_library_derivatives_item ON library_derivatives(item_id, kind);

CREATE TABLE library_shares (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  item_id TEXT NOT NULL REFERENCES library_items(id) ON DELETE CASCADE,
  share_token_hash TEXT NOT NULL UNIQUE,
  expires_at TEXT,
  revoked_at TEXT,
  views INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_library_shares_item ON library_shares(item_id);
CREATE INDEX idx_library_shares_user ON library_shares(user_id);

CREATE TABLE receipts (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  source_kind TEXT NOT NULL,
  source_id TEXT NOT NULL,
  source_hash TEXT NOT NULL,
  payload_ciphertext TEXT NOT NULL,
  confidence REAL NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'pending_confirmation',
  issued_at TEXT,
  confirmation_command_id TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(user_id, source_kind, source_id, source_hash)
);
CREATE INDEX idx_receipts_user ON receipts(user_id, created_at);
CREATE INDEX idx_receipts_issued ON receipts(issued_at);

CREATE TABLE subscriptions (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  receipt_id TEXT,
  merchant_ciphertext TEXT,
  name_ciphertext TEXT,
  amount_cents INTEGER NOT NULL DEFAULT 0,
  currency TEXT NOT NULL DEFAULT 'USD',
  billing_cycle TEXT NOT NULL DEFAULT 'monthly',
  renewal_at TEXT,
  status TEXT NOT NULL DEFAULT 'active',
  price_history_json TEXT NOT NULL DEFAULT '[]',
  payload_ciphertext TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_subscriptions_user ON subscriptions(user_id, renewal_at);

CREATE TABLE obligations (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  receipt_id TEXT,
  subscription_id TEXT,
  kind TEXT NOT NULL,
  title TEXT NOT NULL,
  due_at TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'open',
  reminded_at TEXT,
  snoozed_until TEXT,
  source_kind TEXT,
  source_id TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_obligations_user ON obligations(user_id, due_at, status);
