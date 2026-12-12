#!/usr/bin/env bash
# Runs once, on the first start of a node (after init_shards.sh).
# Shard registry: database shard_registry with table shards (shard key -> JDBC URL),
# shared by all application instances instead of a local mapping file.
#   REGISTRY_ROLE=primary  (postgres_00): creates the table, fills it, publishes it;
#   REGISTRY_ROLE=replica  (postgres_01..03): copy kept up to date by logical replication.
# Changes (shard-move.sh) are written on the primary only.
set -euo pipefail

ROLE="${REGISTRY_ROLE:-}"
[ -n "$ROLE" ] || exit 0

echo "Creating shard registry ($ROLE)"
psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres \
     -c "CREATE DATABASE shard_registry OWNER \"$POSTGRES_USER\""

psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d shard_registry <<'SQL'
CREATE TABLE shards (
    shard_key  CHAR(1) PRIMARY KEY CHECK (shard_key ~ '^[0-9a-f]$'),
    jdbc_url   TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
SQL

if [ "$ROLE" == "primary" ]; then
  # Initial layout: db_0..db_3 on postgres_00, db_4..db_7 on postgres_01, ...
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d shard_registry <<'SQL'
INSERT INTO shards (shard_key, jdbc_url)
SELECT k, format('jdbc:postgresql://postgres_%s:5432/db_%s',
                 lpad(((position(k IN '0123456789abcdef') - 1) / 4)::text, 2, '0'), k)
FROM regexp_split_to_table('0123456789abcdef', '') AS k;
CREATE PUBLICATION shard_registry_pub FOR TABLE shards;
SQL
else
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d shard_registry \
       -c "CREATE SUBSCRIPTION shard_registry_sub_${NODE_NAME:?NODE_NAME is not set}
           CONNECTION 'host=${REGISTRY_PRIMARY:-postgres_00} port=5432 dbname=shard_registry user=$POSTGRES_USER password=$POSTGRES_PASSWORD'
           PUBLICATION shard_registry_pub"
fi
