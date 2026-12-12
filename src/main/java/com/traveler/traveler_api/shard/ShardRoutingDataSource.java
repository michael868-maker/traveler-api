package com.traveler.traveler_api.shard;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * DataSource that hands out connections of the shard chosen in ShardContext.
 * Without a shard key (application start-up, schema validation) shard "0" is used.
 */
public class ShardRoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey(){
        return ShardContext.get();
    }
}
