#!/usr/bin/env bash
# ============================================================================
# shard-sql: apply one SQL file (DDL/DML) to ALL 16 shard databases atomically.
#
# Usage (from the project root):
#   docker compose run --rm tools tools/shard-sql.sh <file.sql>
#
# How it works (two-phase commit, PostgreSQL PREPARE TRANSACTION):
#   Phase 1: for every database from shards/mapping.json open a connection,
#            BEGIN, run the whole file, PREPARE TRANSACTION. A prepared
#            transaction keeps all changes and locks but is not visible yet,
#            and PostgreSQL guarantees that it can be committed later.
#   Phase 2: if the file succeeded on all 16 databases -> COMMIT PREPARED on all;
#            if it failed on any database -> ROLLBACK PREPARED on those already
#            prepared, so no database keeps the changes.
# The file must not contain BEGIN/COMMIT/ROLLBACK itself.
# Needs max_prepared_transactions > 0 on the shard nodes (see docker-compose.yml).
# ============================================================================
set -uo pipefail

FILE="${1:-}"
MAPPING="${MAPPING_FILE:-shards/mapping.json}"

if [ -z "$FILE" ] || [ ! -f "$FILE" ]; then
  echo "Usage: shard-sql.sh <file.sql>   (file not found: '$FILE')"
  exit 2
fi
if [ ! -f "$MAPPING" ]; then
  echo "Mapping file not found: $MAPPING"
  exit 2
fi

# "0": "jdbc:postgresql://postgres_00:5432/db_0"  ->  0 postgres_00 5432 db_0
mapfile -t SHARDS < <(grep -oE '"[0-9a-f]"[[:space:]]*:[[:space:]]*"jdbc:postgresql://[^"]+"' "$MAPPING" \
  | sed -E 's#^"([0-9a-f])".*jdbc:postgresql://([^:/]+):([0-9]+)/([^"?]+).*#\1 \2 \3 \4#')

if [ "${#SHARDS[@]}" -ne 16 ]; then
  echo "Expected 16 shards in $MAPPING, found ${#SHARDS[@]}"
  exit 2
fi

TX="shard_sql_$(date +%Y%m%d%H%M%S)_$$"
PREPARED=()
FAILED=""
# Do not wait forever for locks held by someone else
export PGOPTIONS="${PGOPTIONS:--c lock_timeout=10s}"

rollback_prepared() {
  for p in "${PREPARED[@]}"; do
    read -r key host port db <<< "$p"
    echo "ROLLBACK PREPARED '${TX}_${key}';" | psql_run "$host" "$port" "$db" >/dev/null \
      && echo "[$key] $db: rolled back" || echo "[$key] $db: ROLLBACK FAILED, check pg_prepared_xacts"
  done
}

# Ctrl+C during phase 1: do not leave prepared transactions behind
on_interrupt() {
  echo "== Interrupted -> ROLLBACK PREPARED on ${#PREPARED[@]} prepared shard(s)"
  rollback_prepared
  exit 130
}
trap on_interrupt INT TERM

psql_run() { # host port db  (SQL from stdin)
  psql -X -h "$1" -p "$2" -d "$3" -v ON_ERROR_STOP=1 2>&1
}

echo "== Phase 1: run '$FILE' and PREPARE on every shard (transaction id $TX)"
for s in "${SHARDS[@]}"; do
  read -r key host port db <<< "$s"
  out=$( { echo "BEGIN;"; cat "$FILE"; echo; echo "PREPARE TRANSACTION '${TX}_${key}';"; } \
         | psql_run "$host" "$port" "$db" )
  rc=$?
  if [ $rc -eq 0 ]; then
    PREPARED+=("$key $host $port $db")
    echo "[$key] $db @ $host: OK, prepared"
    echo "$out" | grep -v -E '^(BEGIN|PREPARE TRANSACTION)$' | sed 's/^/      /'
  else
    echo "[$key] $db @ $host: FAILED"
    echo "$out" | sed 's/^/      /'
    FAILED="$key"
    break
  fi
done

if [ -n "$FAILED" ]; then
  echo "== Phase 2: error on shard $FAILED -> ROLLBACK PREPARED on ${#PREPARED[@]} prepared shard(s)"
  rollback_prepared
  echo "RESULT: nothing was changed on any shard"
  exit 1
fi

echo "== Phase 2: success on all 16 shards -> COMMIT PREPARED"
trap '' INT TERM   # phase 2 must not be interrupted half-way
ERR=0
for p in "${PREPARED[@]}"; do
  read -r key host port db <<< "$p"
  if echo "COMMIT PREPARED '${TX}_${key}';" | psql_run "$host" "$port" "$db" >/dev/null; then
    echo "[$key] $db: committed"
  else
    echo "[$key] $db: COMMIT FAILED, transaction ${TX}_${key} is still prepared (see pg_prepared_xacts)"
    ERR=1
  fi
done
if [ $ERR -eq 0 ]; then
  echo "RESULT: committed on all 16 shards"
fi
exit $ERR
