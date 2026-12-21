ALTER TABLE IF EXISTS resource_group
    ADD COLUMN IF NOT EXISTS parent_id BIGINT NULL REFERENCES resource_group (id);

CREATE INDEX IF NOT EXISTS idx_resource_group_parent ON resource_group (parent_id);
