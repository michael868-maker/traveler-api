-- Demo for tools/shard-sql.sh: fails on one shard (db_7) on purpose.
-- The DELETE runs on db_0..db_6 first, then the error on db_7 must roll it back
-- on ALL shards: shard_info must stay unchanged everywhere.
DELETE FROM shard_info;
SELECT 1 / (CASE WHEN current_database() = 'db_7' THEN 0 ELSE 1 END) AS check_shard;
