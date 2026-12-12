-- Read-only check: how many rows shard_info has on every shard.
SELECT current_database() AS db, count(*) AS rows FROM shard_info;
