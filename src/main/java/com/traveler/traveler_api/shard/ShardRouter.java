package com.traveler.traveler_api.shard;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps one small HikariCP pool per shard database (16 pools) behind a routing
 * DataSource. reload() re-reads the mapping and replaces the pools of the shards
 * whose address changed (after a shard was moved to another node).
 */
@Component
public class ShardRouter {

    private static final Logger log = LoggerFactory.getLogger(ShardRouter.class);

    private final ShardMapping mapping;
    private final String user;
    private final String password;
    private final int poolSize;
    private volatile MeterRegistry meterRegistry; // pool metrics per shard (Lab 7), set by ShardPoolMetrics

    private final ShardRoutingDataSource routing = new ShardRoutingDataSource();
    private final Map<String, String> urls = new HashMap<>();
    private final Map<String, HikariDataSource> pools = new HashMap<>();

    public ShardRouter(ShardMapping mapping,
                       @Value("${spring.datasource.username}") String user,
                       @Value("${spring.datasource.password}") String password,
                       @Value("${app.shards.pool-size:4}") int poolSize){
        this.mapping = mapping;
        this.user = user;
        this.password = password;
        this.poolSize = poolSize;
        for (Map.Entry<String, String> e : mapping.load().entrySet()) {
            urls.put(e.getKey(), e.getValue());
            pools.put(e.getKey(), createPool(e.getKey(), e.getValue()));
        }
        applyTargets();
    }

    public DataSource dataSource(){
        return routing;
    }

    /** Publishes the metrics of all shard pools (and of pools created later) to Micrometer. */
    public synchronized void bindMetrics(MeterRegistry registry){
        this.meterRegistry = registry;
        for (HikariDataSource ds : pools.values()) {
            if (ds.getMetricsTrackerFactory() == null) {
                ds.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(registry));
            }
        }
    }

    /** Re-reads the mapping; returns the shard keys whose address has changed. */
    public synchronized List<String> reload(){
        Map<String, String> fresh = mapping.load();
        List<String> changed = new ArrayList<>();
        List<HikariDataSource> old = new ArrayList<>();
        for (Map.Entry<String, String> e : fresh.entrySet()) {
            String key = e.getKey();
            if (!e.getValue().equals(urls.get(key))) {
                changed.add(key);
                old.add(pools.get(key));
                urls.put(key, e.getValue());
                pools.put(key, createPool(key, e.getValue()));
            }
        }
        if (!changed.isEmpty()) {
            applyTargets();
            for (HikariDataSource ds : old) {
                if (ds != null) {
                    ds.close();
                }
            }
            log.info("Shard mapping reloaded, moved shards: {}", changed);
        }
        return changed;
    }

    private void applyTargets(){
        routing.setTargetDataSources(new HashMap<>(pools));
        routing.setDefaultTargetDataSource(pools.get("0"));
        routing.afterPropertiesSet();
    }

    private HikariDataSource createPool(String key, String url){
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("shard-" + key);
        ds.setJdbcUrl(url);
        ds.setUsername(user);
        ds.setPassword(password);
        ds.setMaximumPoolSize(poolSize);
        ds.setMinimumIdle(1);
        ds.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        MeterRegistry registry = meterRegistry;
        if (registry != null) {
            // hikaricp_* metrics with tag pool="shard-<key>" for Prometheus/Grafana
            ds.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(registry));
        }
        return ds;
    }
}
