#!/usr/bin/env bash
# Runs once, on the first start of a shard node (empty data volume).
# Creates the shard databases listed in SHARD_DBS (e.g. "db_0 db_1 db_2 db_3")
# and applies the same schema (tables, triggers, indexes) to each of them.
set -euo pipefail

for db in $SHARD_DBS; do
  echo "Creating shard database: $db"
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres \
       -c "CREATE DATABASE $db OWNER \"$POSTGRES_USER\""
  for f in $(find /docker-entrypoint-migrations -maxdepth 1 -type f -name "*.sql" | sort); do
    echo "  applying $f to $db"
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$db" -f "$f"
  done
done
