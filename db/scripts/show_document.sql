-- Lab 8: one plan document with its locations as a JSONB array
SELECT id, title, jsonb_pretty(locations) AS locations
FROM travel_plans
WHERE jsonb_array_length(locations) > 0
LIMIT 1;
