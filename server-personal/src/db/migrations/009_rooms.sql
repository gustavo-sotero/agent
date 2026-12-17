-- Rooms, agents, tasks, room messages, shared files and isolated memory namespaces.

CREATE TABLE rooms (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  objective TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'active',
  max_agents INTEGER NOT NULL DEFAULT 4,
  budget_cents INTEGER NOT NULL DEFAULT 0,
  spent_cents INTEGER NOT NULL DEFAULT 0,
  max_turns INTEGER NOT NULL DEFAULT 0,
  turns_used INTEGER NOT NULL DEFAULT 0,
  time_limit_ms INTEGER NOT NULL DEFAULT 0,
  started_at TEXT,
  closed_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_rooms_user ON rooms(user_id, created_at);

CREATE TABLE room_agents (
  id TEXT PRIMARY KEY,
  room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  role TEXT NOT NULL DEFAULT 'specialist',
  instructions TEXT NOT NULL DEFAULT '',
  memory_scope TEXT NOT NULL DEFAULT 'room',
  model TEXT,
  status TEXT NOT NULL DEFAULT 'active',
  cost_cents INTEGER NOT NULL DEFAULT 0,
  tokens INTEGER NOT NULL DEFAULT 0,
  turns INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(room_id, name)
);
CREATE INDEX idx_room_agents_room ON room_agents(room_id);

CREATE TABLE room_tasks (
  id TEXT PRIMARY KEY,
  room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  owner_agent_id TEXT NOT NULL REFERENCES room_agents(id) ON DELETE CASCADE,
  status TEXT NOT NULL DEFAULT 'assigned',
  parent_task_id TEXT,
  created_by_agent_id TEXT,
  result TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX idx_room_tasks_room ON room_tasks(room_id, created_at);
CREATE INDEX idx_room_tasks_owner ON room_tasks(owner_agent_id);

CREATE TABLE room_messages (
  id TEXT PRIMARY KEY,
  room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  sender_type TEXT NOT NULL DEFAULT 'user',
  sender_agent_id TEXT,
  channel TEXT NOT NULL DEFAULT 'room',
  content TEXT NOT NULL,
  meta_json TEXT NOT NULL DEFAULT '{}',
  created_at TEXT NOT NULL
);
CREATE INDEX idx_room_messages_room ON room_messages(room_id, created_at);

CREATE TABLE room_shared_files (
  id TEXT PRIMARY KEY,
  room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  agent_id TEXT,
  path TEXT NOT NULL,
  name TEXT NOT NULL,
  file_id TEXT,
  library_item_id TEXT,
  sha256 TEXT NOT NULL,
  size_bytes INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  UNIQUE(room_id, path)
);
CREATE INDEX idx_room_shared_files_room ON room_shared_files(room_id);

CREATE TABLE room_agent_memory (
  room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
  agent_id TEXT NOT NULL REFERENCES room_agents(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  key TEXT NOT NULL,
  value TEXT NOT NULL,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  PRIMARY KEY (room_id, agent_id, key)
);
