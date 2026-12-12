#!/usr/bin/env bash
# ============================================================================
# shard-move: move one shard database (db_0..db_f) to another PostgreSQL node
# without stopping the application.
#
# Usage (from the project root):
#   docker compose run --rm tools tools/shard-move.sh <shard key 0..f> <target node>
#   example: docker compose run --rm tools tools/shard-move.sh 7 postgres_02
#
# Steps:
#   1. On the target node: create the database and copy the schema (pg_dump -s),
#      create a logical replication subscription to the source database.
#   2. Wait until the initial copy of all tables is finished (state 'r').
#   3. Lock all tables of the source database (EXCLUSIVE mode: reads still work,
#      writes wait). The lock is held in one transaction until step 6.
#   4. Wait until the target has received everything written before the lock,
#      compare row counts, then drop the subscription: the target is now the master.
#   5. Point the shard to the target node in shards/mapping.json.
#   6. Signal the move in the old database: terminate its connections and rename
#      its tables to *_moved (inside the locked transaction, committed after the
#      mapping is updated). The application gets the error
#      "relation does not exist" (42P01), re-reads mapping.json and continues
#      with the new node.
# The old database is kept (with *_moved tables) as a backup and can be dropped later.
# ============================================================================
set -uo pipefail

KEY="${1:-}"
TARGET="${2:-}"
MAPPING="${MAPPING_FILE:-shards/mapping.json}"
SYNC_TIMEOUT="${SYNC_TIMEOUT:-120}"
export PGOPTIONS="${PGOPTIONS:--c lock_timeout=10s}"

if [[ ! "$KEY" =~ ^[0-9a-f]$ ]] || [ -z "$TARGET" ]; then
  echo "Usage: shard-move.sh <shard key 0..f> <target node[:port]>"
  exit 2
fi
T_HOST="${TARGET%%:*}"
T_PORT=5432
[[ "$TARGET" == *:* ]] && T_PORT="${TARGET##*:}"

line=$(grep -oE "\"$KEY\"[[:space:]]*:[[:space:]]*\"jdbc:postgresql://[^\"]+\"" "$MAPPING")
if [ -z "$line" ]; then
  echo "Shard '$KEY' not found in $MAPPING"
  exit 2
fi
read -r S_HOST S_PORT DB <<< "$(echo "$line" | sed -E 's#.*jdbc:postgresql://([^:/]+):([0-9]+)/([^"?]+).*#\1 \2 \3#')"

if [ "$S_HOST:$S_PORT" == "$T_HOST:$T_PORT" ]; then
  echo "Shard $KEY ($DB) is already on $T_HOST:$T_PORT"
  exit 2
fi

NAME="move_${DB}"
src() { psql -X -q -t -A -v ON_ERROR_STOP=1 -h "$S_HOST" -p "$S_PORT" -d "$DB" "$@"; }
tgt() { psql -X -q -t -A -v ON_ERROR_STOP=1 -h "$T_HOST" -p "$T_PORT" -d "$DB" "$@"; }
step() { echo; echo "== $(date +%H:%M:%S) $*"; }
CREATED=0   # target database created by this run
PROMOTED=0  # target already promoted, no way back automatically
fail() {
  echo "ERROR: $*"
  if [ "$CREATED" == "1" ] && [ "$PROMOTED" == "0" ]; then
    echo "Cleanup: the old database stays the master, removing the copy on $T_HOST"
    [ -n "${LOCKER_PID:-}" ] && kill "$LOCKER_PID" 2>/dev/null   # releases the lock
    tgt -c "DROP SUBSCRIPTION IF EXISTS $NAME" >/dev/null 2>&1
    psql -X -q -h "$T_HOST" -p "$T_PORT" -d postgres -c "DROP DATABASE IF EXISTS $DB" >/dev/null 2>&1
    src -c "DROP PUBLICATION IF EXISTS $NAME" >/dev/null 2>&1
  fi
  exit 1
}

echo "Moving shard $KEY: $DB  $S_HOST:$S_PORT  ->  $T_HOST:$T_PORT"

# ---- 1. target database, schema, subscription --------------------------------
step "1. Create $DB on $T_HOST and copy the schema"
exists=$(psql -X -t -A -h "$T_HOST" -p "$T_PORT" -d postgres \
         -c "SELECT 1 FROM pg_database WHERE datname = '$DB'") || fail "cannot connect to $T_HOST"
if [ "$exists" == "1" ]; then
  fail "$DB already exists on $T_HOST (an old copy?). Drop it first: DROP DATABASE $DB;"
fi
psql -X -q -v ON_ERROR_STOP=1 -h "$T_HOST" -p "$T_PORT" -d postgres \
     -c "CREATE DATABASE $DB OWNER \"$PGUSER\"" || fail "CREATE DATABASE"
CREATED=1
pg_dump -s -h "$S_HOST" -p "$S_PORT" -d "$DB" | tgt >/dev/null || fail "schema copy"
TABLES=$(src -c "SELECT string_agg(quote_ident(tablename), ', ' ORDER BY tablename)
                 FROM pg_tables WHERE schemaname = 'public'")
echo "tables: $TABLES"

step "1. Logical replication: publication on $S_HOST, subscription on $T_HOST"
src -c "CREATE PUBLICATION $NAME FOR ALL TABLES" || fail "CREATE PUBLICATION"
tgt -c "CREATE SUBSCRIPTION $NAME
        CONNECTION 'host=$S_HOST port=$S_PORT dbname=$DB user=$PGUSER password=$PGPASSWORD'
        PUBLICATION $NAME" || fail "CREATE SUBSCRIPTION"

# ---- 2. initial copy ----------------------------------------------------------
step "2. Wait for the initial data copy"
for ((i = 0; i < SYNC_TIMEOUT; i++)); do
  pending=$(tgt -c "SELECT count(*) FROM pg_subscription_rel WHERE srsubstate <> 'r'")
  [ "$pending" == "0" ] && break
  sleep 1
done
[ "$pending" == "0" ] || fail "initial copy did not finish in ${SYNC_TIMEOUT}s"
echo "all tables are synchronized (state 'r'), changes are streamed continuously"

# ---- 3. exclusive lock on the source -----------------------------------------
# A separate psql session that keeps the transaction (and the lock) open
# until the very end of the move.
coproc LOCKER { psql -X -q -t -A -v ON_ERROR_STOP=1 -h "$S_HOST" -p "$S_PORT" -d "$DB" 2>&1; }
lq() { # run SQL in the locking session and print its output
  echo "$1"$'\n'"SELECT 'EOQ';" >&"${LOCKER[1]}"
  local out
  while read -r -t 60 out <&"${LOCKER[0]}"; do
    [ "$out" == "EOQ" ] && return 0
    echo "$out"
  done
  return 1
}

step "3. Lock all tables of $DB on $S_HOST (EXCLUSIVE: reads allowed, writes wait)"
LSN=$(lq "BEGIN; LOCK TABLE $TABLES IN EXCLUSIVE MODE; SELECT pg_current_wal_lsn();")
[[ "$LSN" =~ ^[0-9A-F]+/[0-9A-F]+$ ]] || fail "could not lock the tables: $LSN"
echo "locked; WAL position at lock time: $LSN"

# ---- 4. catch up --------------------------------------------------------------
step "4. Wait until $T_HOST has applied everything up to $LSN"
for ((i = 0; i < 60; i++)); do
  done_=$(src -c "SELECT confirmed_flush_lsn >= '$LSN'::pg_lsn FROM pg_replication_slots
                   WHERE slot_name = '$NAME'")
  [ "$done_" == "t" ] && break
  sleep 1
done
[ "$done_" == "t" ] || fail "target did not catch up in 60s (lock is released on exit)"
for t in ${TABLES//,/ }; do
  a=$(src -c "SELECT count(*) FROM $t"); b=$(tgt -c "SELECT count(*) FROM $t")
  echo "  $t: source $a rows, target $b rows"
  [ "$a" == "$b" ] || fail "row counts differ for $t"
done

# ---- 6a. prepare the signal in the old database (not committed yet) ----------
step "6. Old $DB on $S_HOST: drop other connections, rename tables to *_moved (in the locked transaction)"
SQL="SET LOCAL lock_timeout = '30s';
SELECT 'terminated connections: ' || count(pg_terminate_backend(pid)) FROM pg_stat_activity
 WHERE datname = '$DB' AND pid <> pg_backend_pid();"
for t in ${TABLES//,/ }; do SQL+=$'\n'"ALTER TABLE $t RENAME TO ${t}_moved;"; done
out=$(lq "$SQL") ; echo "  $out"
[[ "$out" == *ERROR* ]] && fail "rename failed, the old database stays the master"

# ---- 4b. promote the target -----------------------------------------------------
step "4. Promote: drop the subscription, $DB on $T_HOST becomes the master"
tgt -c "DROP SUBSCRIPTION $NAME" || fail "DROP SUBSCRIPTION (old database stays the master)"
PROMOTED=1

# ---- 5. mapping ----------------------------------------------------------------
step "5. Update $MAPPING"
NEW_URL="jdbc:postgresql://$T_HOST:$T_PORT/$DB"
sed -E "s#(\"$KEY\"[[:space:]]*:[[:space:]]*\")jdbc:postgresql://[^\"]+(\")#\1$NEW_URL\2#" \
    "$MAPPING" > "$MAPPING.tmp" && cat "$MAPPING.tmp" > "$MAPPING" && rm -f "$MAPPING.tmp" \
    || fail "mapping update"
grep "\"$KEY\"" "$MAPPING"

# ---- 6b. commit: the rename becomes visible, the lock is released -------------
step "6. Commit in the old database: its tables are now *_moved"
lq "COMMIT;" >/dev/null || fail "commit of the rename"
eval "exec ${LOCKER[1]}>&-"
wait "$LOCKER_PID" 2>/dev/null
src -c "DROP PUBLICATION $NAME" || echo "warning: could not drop publication $NAME"

step "Done: shard $KEY ($DB) now lives on $T_HOST:$T_PORT"
echo "The application re-reads $MAPPING on the first error from the old database"
echo "(or immediately after: POST /shards/reload)."
echo "Old copy with *_moved tables stays on $S_HOST; drop it when not needed: DROP DATABASE $DB;"
