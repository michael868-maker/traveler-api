package com.traveler.traveler_api.shard;

/**
 * Shard key of the current request thread. Must be set BEFORE a transaction starts,
 * because the transaction takes its connection from the shard chosen here.
 */
public final class ShardContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private ShardContext(){
    }

    public static void set(String shardKey){
        CURRENT.set(shardKey);
    }

    public static String get(){
        return CURRENT.get();
    }

    public static void clear(){
        CURRENT.remove();
    }
}
