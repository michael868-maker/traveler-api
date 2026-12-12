-- Lab 8 demo data (old schema with the locations table): in every shard 10 plans
-- with 2 locations each. Ids end with the shard key, so every row is in its shard.
-- Run before the migration: tools/shard-sql.sh db/scripts/seed_locations.sql
INSERT INTO travel_plans (id, title, budget, currency)
SELECT overlay(gen_random_uuid()::text PLACING right(current_database(), 1) FROM 36)::uuid,
       'Seed plan ' || g, 100 * g, 'EUR'
FROM generate_series(1, 10) AS g;

INSERT INTO locations (id, travel_plan_id, name, latitude, longitude, budget)
SELECT overlay(gen_random_uuid()::text PLACING right(current_database(), 1) FROM 36)::uuid,
       p.id, 'Seed location ' || n, 50.9 + n / 100.0, 34.8 + n / 100.0, 10 * n
FROM travel_plans p, generate_series(1, 2) AS n
WHERE p.title LIKE 'Seed plan%';

SELECT current_database() AS db,
       (SELECT count(*) FROM travel_plans) AS plans,
       (SELECT count(*) FROM locations) AS locations;
