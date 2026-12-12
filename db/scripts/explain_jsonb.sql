-- Lab 8: a location is found by its id through the GIN index on travel_plans.locations.
-- seqscan is switched off only because a demo shard has few rows (the planner would
-- choose a full scan for 10 rows); with real data volume the index is chosen by itself.
SET enable_seqscan = off;
EXPLAIN (ANALYZE, COSTS OFF)
SELECT p.id, p.title
FROM travel_plans p
WHERE p.locations @> jsonb_build_array(jsonb_build_object('id',
      (SELECT locations -> 0 ->> 'id' FROM travel_plans WHERE jsonb_array_length(locations) > 0 LIMIT 1)));
