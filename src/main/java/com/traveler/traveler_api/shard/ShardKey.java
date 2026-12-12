package com.traveler.traveler_api.shard;

import java.util.UUID;

/**
 * Shard key = the last hex character of a travel plan id (0..9, a..f): 16 shards.
 * A location gets an id that ends with the same character as its plan id,
 * so the location lives in the same shard and can be found by its own id.
 */
public final class ShardKey {

    private ShardKey(){
    }

    public static String of(UUID id){
        String s = id.toString();
        return s.substring(s.length() - 1);
    }

    // Random id that belongs to the same shard as the given plan id
    public static UUID newIdInShardOf(UUID planId){
        String random = UUID.randomUUID().toString();
        return UUID.fromString(random.substring(0, random.length() - 1) + of(planId));
    }
}
