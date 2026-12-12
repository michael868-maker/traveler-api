package com.traveler.traveler_api.shard;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;

/**
 * The application DataSource is the routing DataSource of ShardRouter:
 * JPA, transactions and JdbcTemplate work with it as with a single database.
 */
@Configuration
public class ShardDataSourceConfig {

    @Bean
    @Primary
    public DataSource dataSource(ShardRouter router){
        return router.dataSource();
    }
}
