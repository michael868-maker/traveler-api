#!/usr/bin/env bash
# Shows the shard registry on every node (primary postgres_00 and its replicas),
# to check that a change made on the primary has reached all of them.
# Usage: docker compose run --rm tools tools/registry-show.sh [shard key]
KEY="${1:-}"
WHERE=""
[ -n "$KEY" ] && WHERE="WHERE shard_key = '$KEY'"
for node in postgres_00 postgres_01 postgres_02 postgres_03; do
  echo "== $node"
  psql -X -h "$node" -d shard_registry \
       -c "SELECT shard_key, jdbc_url, updated_at FROM shards $WHERE ORDER BY shard_key" \
    | grep -v '^$' | sed 's/^/   /'
done
