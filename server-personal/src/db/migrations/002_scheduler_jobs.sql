-- Scheduler routine definitions mirror, job lifecycle extensions and key-value state.

CREATE TABLE routines (
  routine_id TEXT NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  prompt TEXT NOT NULL DEFAULT '',
  location TEXT NOT NULL DEFAULT 'phone',
  schedule_kind TEXT NOT NULL,
  schedule_spec TEXT NOT NULL,
  schedule_json TEXT NOT NULL,
  predicate TEXT,
  enabled INTEGER NOT NULL DEFAULT 1,
  deleted INTEGER NOT NULL DEFAULT 0,
  executor TEXT NOT NULL DEFAULT 'model',
  executor_json TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  PRIMARY KEY (user_id, routine_id)
);
CREATE INDEX idx_routines_user_enabled ON routines(user_id, enabled, deleted);

ALTER TABLE schedules ADD COLUMN name TEXT;
ALTER TABLE schedules ADD COLUMN location TEXT;
ALTER TABLE schedules ADD COLUMN next_run_at TEXT;
ALTER TABLE schedules ADD COLUMN last_run_at TEXT;

ALTER TABLE schedule_runs ADD COLUMN job_id TEXT;
ALTER TABLE schedule_runs ADD COLUMN location TEXT;
CREATE INDEX idx_schedule_runs_job ON schedule_runs(job_id);
CREATE INDEX idx_schedule_runs_state ON schedule_runs(state);

ALTER TABLE jobs ADD COLUMN error TEXT;
ALTER TABLE jobs ADD COLUMN not_before TEXT;
ALTER TABLE jobs ADD COLUMN heartbeat_at TEXT;
ALTER TABLE jobs ADD COLUMN dead_letter INTEGER NOT NULL DEFAULT 0;
ALTER TABLE jobs ADD COLUMN max_attempts INTEGER NOT NULL DEFAULT 3;
CREATE INDEX idx_jobs_state_not_before ON jobs(state, not_before);
CREATE INDEX idx_jobs_heartbeat ON jobs(state, heartbeat_at);
CREATE INDEX idx_jobs_user_created ON jobs(user_id, created_at);

CREATE TABLE kv_state (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
