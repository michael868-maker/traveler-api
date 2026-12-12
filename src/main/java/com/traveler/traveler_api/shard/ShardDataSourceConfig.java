package com.traveler.traveler_api.shard;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * One small HikariCP pool per shard database (16 pools) behind a routing DataSource.
 * JPA, transactions and JdbcTemplate work with the routing DataSource as with a single DB.
 */
@Configuration
public class ShardDataSourceConfig {

    @Bean
    @Primary
    public DataSource dataSource(ShardMapping mapping,
                                 @Value("${spring.datasource.username}") String user,
                                 @Value("${spring.datasource.password}") String password,
                                 @Value("${app.shards.pool-size:4}") int poolSize){
        Map<Object, Object> targets = new HashMap<>();
        for (Map.Entry<String, String> e : mapping.load().entrySet()) {
            HikariDataSource ds = new HikariDataSource();
            ds.setPoolName("shard-" + e.getKey());
            ds.setJdbcUrl(e.getValue());
            ds.setUsername(user);
            ds.setPassword(password);
            ds.setMaximumPoolSize(poolSize);
            ds.setMinimumIdle(1);
            ds.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
            targets.put(e.getKey(), ds);
        }
        ShardRoutingDataSource routing = new ShardRoutingDataSource();
        routing.setTargetDataSources(targets);
        routing.setDefaultTargetDataSource(targets.get("0"));
        routing.afterPropertiesSet();
        return routing;
    }
}
