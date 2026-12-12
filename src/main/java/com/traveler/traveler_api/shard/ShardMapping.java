package com.traveler.traveler_api.shard;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the mapping file: shard key (0..f) -> JDBC URL of the shard database.
 * The file is a flat JSON object, e.g. { "0": "jdbc:postgresql://postgres_00:5432/db_0", ... }
 */
@Component
public class ShardMapping {

    public static final String KEYS = "0123456789abcdef";

    private static final Pattern ENTRY = Pattern.compile("\"([0-9a-f])\"\\s*:\\s*\"([^\"]+)\"");

    private final Path file;

    public ShardMapping(@Value("${app.shards.mapping-file}") String file){
        this.file = Path.of(file);
    }

    public Map<String, String> load(){
        String json;
        try {
            json = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read shard mapping file " + file.toAbsolutePath(), e);
        }
        Map<String, String> result = new LinkedHashMap<>();
        Matcher m = ENTRY.matcher(json);
        while (m.find()) {
            result.put(m.group(1), m.group(2));
        }
        for (char c : KEYS.toCharArray()) {
            if (!result.containsKey(String.valueOf(c))) {
                throw new IllegalStateException("Shard mapping has no entry for key '" + c + "'");
            }
        }
        return result;
    }
}
