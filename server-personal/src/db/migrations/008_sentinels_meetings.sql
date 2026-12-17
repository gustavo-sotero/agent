-- Watch topics, evidence snapshots and meetings with consented notes.

CREATE TABLE watch_topics (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  objective TEXT NOT NULL DEFAULT '',
  sources_json TEXT NOT NULL DEFAULT '[]',
  schedule TEXT NOT NULL DEFAULT '*/30 * * * *',
  filters_json TEXT NOT NULL DEFAULT '{}',
  budget_cents INTEGER NOT NULL DEFAULT 0,
  cost_cents INTEGER NOT NULL DEFAULT 0,
  max_per_day INTEGER NOT NULL DEFAULT 24,
  quiet_hours_json TEXT,
  enabled INTEGER NOT NULL DEFAULT 1,
  paused INTEGER NOT NULL DEFAULT 0,
  state_json TEXT NOT NULL DEFAULT '{}',
  runs_today INTEGER NOT NULL DEFAULT 0,
  runs_day TEXT,
  next_run_at TEXT,
  last_run_at TEXT,
  last_status TEXT,
  last_error TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_watch_topics_user ON watch_topics(user_id);
CREATE INDEX idx_watch_topics_due ON watch_topics(enabled, paused, next_run_at);

CREATE TABLE watch_evidence (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  topic_id TEXT NOT NULL REFERENCES watch_topics(id) ON DELETE CASCADE,
  dedupe_key TEXT NOT NULL,
  source_url TEXT NOT NULL,
  content_sha256 TEXT NOT NULL,
  changed INTEGER NOT NULL DEFAULT 0,
  relevant INTEGER NOT NULL DEFAULT 0,
  relevance REAL NOT NULL DEFAULT 0,
  threshold REAL NOT NULL DEFAULT 0,
  snapshot_path TEXT,
  snapshot_digest TEXT,
  citations_json TEXT NOT NULL DEFAULT '[]',
  summary TEXT,
  fired INTEGER NOT NULL DEFAULT 0,
  captured_at TEXT NOT NULL,
  created_at TEXT NOT NULL,
  UNIQUE(topic_id, dedupe_key)
);
CREATE INDEX idx_watch_evidence_topic ON watch_evidence(topic_id, captured_at);
CREATE INDEX idx_watch_evidence_captured ON watch_evidence(captured_at);

CREATE TABLE meetings (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  starts_at TEXT,
  ends_at TEXT,
  event_id TEXT,
  attendees_json TEXT NOT NULL DEFAULT '[]',
  location TEXT,
  status TEXT NOT NULL DEFAULT 'scheduled',
  brief_json TEXT,
  consent_at TEXT,
  summary_json TEXT,
  transcript_status TEXT NOT NULL DEFAULT 'none',
  extraction_json TEXT,
  media_file_id TEXT,
  retention_days INTEGER NOT NULL DEFAULT 30,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_meetings_user ON meetings(user_id, starts_at);

CREATE TABLE meeting_media (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  meeting_id TEXT NOT NULL REFERENCES meetings(id) ON DELETE CASCADE,
  kind TEXT NOT NULL DEFAULT 'notes',
  file_id TEXT,
  file_name TEXT,
  mime TEXT,
  size_bytes INTEGER NOT NULL DEFAULT 0,
  sha256 TEXT,
  consent_at TEXT NOT NULL,
  engine TEXT,
  status TEXT NOT NULL DEFAULT 'uploaded',
  error TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_meeting_media_meeting ON meeting_media(meeting_id);
CREATE INDEX idx_meeting_media_created ON meeting_media(created_at);

CREATE TABLE meeting_transcripts (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  meeting_id TEXT NOT NULL REFERENCES meetings(id) ON DELETE CASCADE,
  media_id TEXT,
  engine TEXT NOT NULL DEFAULT 'text',
  text_ciphertext TEXT NOT NULL,
  redacted_ciphertext TEXT,
  summary_ciphertext TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_meeting_transcripts_meeting ON meeting_transcripts(meeting_id, created_at);

CREATE TABLE meeting_chunks (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  meeting_id TEXT NOT NULL REFERENCES meetings(id) ON DELETE CASCADE,
  transcript_id TEXT,
  chunk_index INTEGER NOT NULL,
  text_ciphertext TEXT NOT NULL,
  embedding BLOB,
  embedding_engine TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX idx_meeting_chunks_meeting ON meeting_chunks(meeting_id, chunk_index);

CREATE TABLE meeting_suggestions (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  meeting_id TEXT NOT NULL REFERENCES meetings(id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  key TEXT NOT NULL DEFAULT '',
  payload_ciphertext TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'suggested',
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_meeting_suggestions_meeting ON meeting_suggestions(meeting_id, kind);
