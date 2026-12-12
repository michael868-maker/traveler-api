-- ============================================================================
-- Lab 8: locations move into a JSONB array inside travel_plans.
-- A plan and its locations become one document (one row, one shard).
-- Applied to existing shards with: tools/shard-sql.sh db/migrations/002_locations_jsonb.sql
-- (all 16 databases or none), on new nodes it runs after 001_schema.sql.
-- Must not contain BEGIN/COMMIT (shard-sql.sh wraps it in a transaction).
-- ============================================================================

-- 1. New column: array of location objects, ordered by visit_order
ALTER TABLE travel_plans ADD COLUMN locations JSONB NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE travel_plans ADD CONSTRAINT check_locations_is_array
    CHECK (jsonb_typeof(locations) = 'array');

-- 2. Move existing rows of the locations table into the documents
UPDATE travel_plans p
SET locations = src.items
FROM (
    SELECT travel_plan_id,
           jsonb_agg(jsonb_strip_nulls(jsonb_build_object(
               'id', id, 'name', name, 'address', address,
               'latitude', latitude, 'longitude', longitude, 'visit_order', visit_order,
               'arrival_date', arrival_date, 'departure_date', departure_date,
               'budget', budget, 'notes', notes, 'version', version, 'created_at', created_at
           )) ORDER BY visit_order) AS items
    FROM locations
    GROUP BY travel_plan_id
) src
WHERE src.travel_plan_id = p.id;

-- 3. GIN index: find the plan that contains a location by its id
--    (WHERE locations @> '[{"id": "..."}]')
CREATE INDEX idx_travel_plans_locations ON travel_plans USING GIN (locations jsonb_path_ops);

-- 4. The old table and its trigger are no longer needed
DROP TABLE locations;
DROP FUNCTION assign_location_order();
