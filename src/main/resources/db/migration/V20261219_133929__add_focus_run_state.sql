ALTER TABLE focuses ADD COLUMN run_session_id UUID;
ALTER TABLE focuses ADD COLUMN state_version INTEGER NOT NULL DEFAULT 1;
ALTER TABLE focuses ADD COLUMN paused_at TIMESTAMP(6);
ALTER TABLE focuses ADD COLUMN paused_sec INTEGER NOT NULL DEFAULT 0;
ALTER TABLE focuses ADD CONSTRAINT ck_focuses_paused_sec_non_negative CHECK (paused_sec >= 0);
