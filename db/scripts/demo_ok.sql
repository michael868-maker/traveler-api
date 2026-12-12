-- Demo for tools/shard-sql.sh: succeeds on every shard.
-- Creates a small service table and writes the name of the current shard into it.
CREATE TABLE IF NOT EXISTS shard_info (
    db_name    TEXT PRIMARY KEY,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO shard_info (db_name) VALUES (current_database())
ON CONFLICT (db_name) DO UPDATE SET updated_at = NOW();
SELECT db_name, updated_at FROM shard_info;
