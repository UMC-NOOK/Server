ALTER TABLE focuses ADD COLUMN abandoned_at TIMESTAMP(6);
ALTER TABLE focuses ADD CONSTRAINT ck_focuses_ended_or_abandoned
    CHECK (ended_at IS NULL OR abandoned_at IS NULL);
