package com.traveler.traveler_api.controller;

import com.traveler.traveler_api.shard.ShardContext;
import com.traveler.traveler_api.shard.ShardMapping;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GET /shards/stats - how many plans and locations each of the 16 shards holds
 * (to check that data is spread evenly).
 */
@RestController
public class ShardStatsController {
    private final JdbcTemplate jdbcTemplate;
    private final ShardMapping mapping;

    public ShardStatsController(JdbcTemplate jdbcTemplate, ShardMapping mapping){
        this.jdbcTemplate = jdbcTemplate;
        this.mapping = mapping;
    }

    @GetMapping("/shards/stats")
    public Map<String, Object> stats(){
        Map<String, Object> result = new LinkedHashMap<>();
        long totalPlans = 0;
        long totalLocations = 0;
        Map<String, String> urls = mapping.load();
        try {
            for (char key : ShardMapping.KEYS.toCharArray()) {
                ShardContext.set(String.valueOf(key));
                Long plans = jdbcTemplate.queryForObject("SELECT count(*) FROM travel_plans", Long.class);
                Long locations = jdbcTemplate.queryForObject("SELECT count(*) FROM locations", Long.class);
                Map<String, Object> shard = new LinkedHashMap<>();
                shard.put("url", urls.get(String.valueOf(key)));
                shard.put("plans", plans);
                shard.put("locations", locations);
                result.put(String.valueOf(key), shard);
                totalPlans += plans;
                totalLocations += locations;
            }
        } finally {
            ShardContext.clear();
        }
        result.put("total_plans", totalPlans);
        result.put("total_locations", totalLocations);
        return result;
    }
}
