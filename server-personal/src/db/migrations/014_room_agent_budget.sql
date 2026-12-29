-- Per-agent cost cap for room expansion approvals.
ALTER TABLE room_agents ADD COLUMN budget_cents INTEGER NOT NULL DEFAULT 0;
