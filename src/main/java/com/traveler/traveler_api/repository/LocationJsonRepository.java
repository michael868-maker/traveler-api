package com.traveler.traveler_api.repository;

import com.traveler.traveler_api.dto.LocationResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.ArrayList;

/**
 * Lab 8: locations are stored as a JSONB array in travel_plans.locations
 * (one document per plan). All work with the array is done in SQL with the
 * PostgreSQL jsonb functions, so Java does not parse JSON itself.
 * Works inside the JPA transaction of the service (same connection, same shard).
 */
@Repository
public class LocationJsonRepository {

    // The array as rows with typed columns
    private static final String SELECT =
            "SELECT l.id, p.id AS plan_id, l.name, l.address, l.latitude, l.longitude, l.visit_order, "
          + "l.arrival_date, l.departure_date, l.budget, l.notes, l.version, l.created_at "
          + "FROM travel_plans p, jsonb_to_recordset(p.locations) AS l(id uuid, name text, address text, "
          + "latitude numeric, longitude numeric, visit_order int, arrival_date timestamptz, "
          + "departure_date timestamptz, budget numeric, notes text, version int, created_at timestamptz) ";

    // Location fields as a jsonb object (parameters: name .. notes)
    private static final String FIELDS =
            "'name', ?::text, 'address', ?::text, 'latitude', ?::numeric(10,6), 'longitude', ?::numeric(11,6), "
          + "'visit_order', ?::int, 'arrival_date', ?::timestamptz, 'departure_date', ?::timestamptz, "
          + "'budget', ?::numeric(10,2), 'notes', ?::text";

    private static final RowMapper<LocationResponse> MAPPER = (rs, n) -> new LocationResponse(
            rs.getObject("id", UUID.class),
            rs.getObject("plan_id", UUID.class),
            rs.getString("name"),
            rs.getString("address"),
            rs.getBigDecimal("latitude"),
            rs.getBigDecimal("longitude"),
            (Integer) rs.getObject("visit_order"),
            rs.getObject("arrival_date", OffsetDateTime.class),
            rs.getObject("departure_date", OffsetDateTime.class),
            rs.getBigDecimal("budget"),
            rs.getString("notes"),
            (Integer) rs.getObject("version"),
            rs.getObject("created_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public LocationJsonRepository(JdbcTemplate jdbc){
        this.jdbc = jdbc;
    }

    public List<LocationResponse> findByPlan(UUID planId){
        return jdbc.query(SELECT + "WHERE p.id = ?::uuid ORDER BY l.visit_order", MAPPER, planId.toString());
    }

    /** All locations of the current shard, grouped by plan (for the list of plans). */
    public Map<UUID, List<LocationResponse>> findAllByPlan(){
        Map<UUID, List<LocationResponse>> result = new LinkedHashMap<>();
        for (LocationResponse l : jdbc.query(SELECT + "ORDER BY p.id, l.visit_order", MAPPER)) {
            result.computeIfAbsent(l.travelPlanId(), k -> new ArrayList<>()).add(l);
        }
        return result;
    }

    /** Finds a location by its own id; the GIN index finds the plan document that contains it. */
    public Optional<LocationResponse> findById(UUID id){
        List<LocationResponse> found = jdbc.query(SELECT
                + "WHERE p.locations @> jsonb_build_array(jsonb_build_object('id', ?::text)) AND l.id = ?::uuid",
                MAPPER, id.toString(), id.toString());
        return found.stream().findFirst();
    }

    public int maxVisitOrder(UUID planId){
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX((e->>'visit_order')::int), 0) "
                + "FROM travel_plans p, jsonb_array_elements(p.locations) e WHERE p.id = ?::uuid",
                Integer.class, planId.toString());
        return max == null ? 0 : max;
    }

    /** Is visit_order already used by another location of the plan (replaces the old UNIQUE constraint). */
    public boolean orderTaken(UUID planId, int visitOrder, UUID exceptId){
        Integer count = jdbc.queryForObject("SELECT count(*) FROM travel_plans p, jsonb_array_elements(p.locations) e "
                + "WHERE p.id = ?::uuid AND (e->>'visit_order')::int = ? AND e->>'id' <> ?",
                Integer.class, planId.toString(), visitOrder, exceptId.toString());
        return count != null && count > 0;
    }

    public void add(UUID planId, UUID id, String name, String address, BigDecimal latitude, BigDecimal longitude,
                    Integer visitOrder, OffsetDateTime arrival, OffsetDateTime departure,
                    BigDecimal budget, String notes){
        jdbc.update("UPDATE travel_plans SET locations = locations || jsonb_build_array(jsonb_strip_nulls("
                + "jsonb_build_object('id', ?::text, " + FIELDS + ", 'version', 1, 'created_at', now()))) "
                + "WHERE id = ?::uuid",
                id.toString(), name, address, latitude, longitude, visitOrder, arrival, departure, budget, notes,
                planId.toString());
    }

    /** Optimistic locking: the element is changed only if it still has the given version. */
    public int updateWithVersion(UUID planId, UUID id, String name, String address, BigDecimal latitude,
                                 BigDecimal longitude, Integer visitOrder, OffsetDateTime arrival,
                                 OffsetDateTime departure, BigDecimal budget, String notes, Integer version){
        return jdbc.update("UPDATE travel_plans p SET locations = ("
                + "SELECT jsonb_agg(CASE WHEN e->>'id' = ? THEN jsonb_strip_nulls(e || jsonb_build_object("
                + FIELDS + ", 'version', (e->>'version')::int + 1)) ELSE e END ORDER BY ord) "
                + "FROM jsonb_array_elements(p.locations) WITH ORDINALITY AS t(e, ord)) "
                + "WHERE p.id = ?::uuid AND p.locations @> jsonb_build_array(jsonb_build_object('id', ?::text, 'version', ?::int))",
                id.toString(), name, address, latitude, longitude, visitOrder, arrival, departure, budget, notes,
                planId.toString(), id.toString(), version);
    }

    public void delete(UUID planId, UUID id){
        jdbc.update("UPDATE travel_plans p SET locations = COALESCE(("
                + "SELECT jsonb_agg(e ORDER BY ord) FROM jsonb_array_elements(p.locations) WITH ORDINALITY AS t(e, ord) "
                + "WHERE e->>'id' <> ?), '[]'::jsonb) WHERE p.id = ?::uuid",
                id.toString(), planId.toString());
    }
}
