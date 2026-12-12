package com.traveler.traveler_api.shard;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Lab 7: after start-up connects the 16 shard connection pools to Micrometer,
 * so Prometheus gets hikaricp_connections_active / idle / pending per shard.
 * Done after start-up to keep the DataSource independent of the MeterRegistry.
 */
@Component
public class ShardPoolMetrics {
    private final ShardRouter router;
    private final MeterRegistry registry;

    public ShardPoolMetrics(ShardRouter router, MeterRegistry registry){
        this.router = router;
        this.registry = registry;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void bind(){
        router.bindMetrics(registry);
    }
}
