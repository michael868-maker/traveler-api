#!/usr/bin/env bash
# Shared by the tools: where the shard mapping (shard key -> JDBC URL) is kept.
#   REGISTRY_HOST set (docker compose tools service): database shard_registry on that node
#   otherwise: the file $MAPPING_FILE (default shards/mapping.json)
MAPPING_FILE="${MAPPING_FILE:-shards/mapping.json}"

# Prints one line per shard: "<key> <host> <port> <database>"
load_mapping() {
  if [ -n "${REGISTRY_HOST:-}" ]; then
    psql -X -q -t -A -F ' ' -h "$REGISTRY_HOST" -d shard_registry \
         -c "SELECT shard_key, jdbc_url FROM shards ORDER BY shard_key" || return 1
  else
    grep -oE '"[0-9a-f]"[[:space:]]*:[[:space:]]*"jdbc:postgresql://[^"]+"' "$MAPPING_FILE" \
      | sed -E 's#^"([0-9a-f])"[[:space:]]*:[[:space:]]*"(.*)"$#\1 \2#'
  fi | sed -E 's#^([0-9a-f]) jdbc:postgresql://([^:/]+):([0-9]+)/([^?]+).*#\1 \2 \3 \4#'
}

# save_mapping <key> <jdbc url>
save_mapping() {
  if [ -n "${REGISTRY_HOST:-}" ]; then
    psql -X -q -v ON_ERROR_STOP=1 -h "$REGISTRY_HOST" -d shard_registry \
         -c "UPDATE shards SET jdbc_url = '$2', updated_at = NOW() WHERE shard_key = '$1'"
  else
    sed -E "s#(\"$1\"[[:space:]]*:[[:space:]]*\")jdbc:postgresql://[^\"]+(\")#\1$2\2#" \
        "$MAPPING_FILE" > "$MAPPING_FILE.tmp" && cat "$MAPPING_FILE.tmp" > "$MAPPING_FILE" \
        && rm -f "$MAPPING_FILE.tmp"
  fi
}

mapping_source() {
  if [ -n "${REGISTRY_HOST:-}" ]; then echo "registry shard_registry@$REGISTRY_HOST"; else echo "file $MAPPING_FILE"; fi
}
