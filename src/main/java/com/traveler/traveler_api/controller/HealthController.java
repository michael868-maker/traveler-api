package com.traveler.traveler_api.controller;

import com.traveler.traveler_api.shard.ShardContext;
import com.traveler.traveler_api.shard.ShardMapping;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class HealthController {
    private final JdbcTemplate jdbcTemplate;

    public HealthController(JdbcTemplate jdbcTemplate){
        this.jdbcTemplate = jdbcTemplate;
    }

    // Healthy only if all 16 shard databases answer
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health(){
        Map<String, Object> shards = new LinkedHashMap<>();
        boolean healthy = true;
        long start = System.currentTimeMillis();
        try {
            for (char key : ShardMapping.KEYS.toCharArray()) {
                ShardContext.set(String.valueOf(key));
                try {
                    jdbcTemplate.queryForObject("SELECT 1", Integer.class);
                    shards.put(String.valueOf(key), "up");
                } catch (Exception e) {
                    shards.put(String.valueOf(key), "down");
                    healthy = false;
                }
            }
        } finally {
            ShardContext.clear();
        }
        long responseTime = System.currentTimeMillis() - start;

        Map<String, Object> database = new LinkedHashMap<>();
        database.put("status", healthy ? "healthy" : "unhealthy");
        database.put("responseTime", responseTime);
        database.put("shards", shards);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", healthy ? "healthy" : "unhealthy");
        body.put("timestamp", OffsetDateTime.now().toString());
        body.put("uptime", ManagementFactory.getRuntimeMXBean().getUptime());
        body.put("database", database);

        if (healthy) {
            return ResponseEntity.ok(body);
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}
