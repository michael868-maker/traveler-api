package com.traveler.traveler_api.shard;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where the shard mapping (shard key 0..f -> JDBC URL of the shard database) is read from:
 *  - the shard registry: table shards in database shard_registry, kept on postgres_00 and
 *    replicated to postgres_01..03 (app.shards.registry-urls, tried in the given order),
 *    so several application instances share one mapping;
 *  - otherwise the local file app.shards.mapping-file, a flat JSON object
 *    { "0": "jdbc:postgresql://postgres_00:5432/db_0", ... } (IntelliJ, CI).
 */
@Component
public class ShardMapping {

    public static final String KEYS = "0123456789abcdef";

    private static final Pattern ENTRY = Pattern.compile("\"([0-9a-f])\"\\s*:\\s*\"([^\"]+)\"");

    private final Path file;
    private final String[] registryUrls;
    private final String user;
    private final String password;

    public ShardMapping(@Value("${app.shards.mapping-file}") String file,
                        @Value("${app.shards.registry-urls:}") String registryUrls,
                        @Value("${spring.datasource.username}") String user,
                        @Value("${spring.datasource.password}") String password){
        this.file = Path.of(file);
        this.registryUrls = registryUrls.isBlank() ? new String[0] : registryUrls.split(",");
        this.user = user;
        this.password = password;
    }

    public String source(){
        return registryUrls.length > 0 ? "registry" : "file " + file;
    }

    public Map<String, String> load(){
        Map<String, String> result = registryUrls.length > 0 ? loadFromRegistry() : loadFromFile();
        for (char c : KEYS.toCharArray()) {
            if (!result.containsKey(String.valueOf(c))) {
                throw new IllegalStateException("Shard mapping has no entry for key '" + c + "'");
            }
        }
        return result;
    }

    // The first registry node that answers wins (primary first, then its replicas)
    private Map<String, String> loadFromRegistry(){
        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", password);
        props.setProperty("connectTimeout", "3");
        SQLException last = null;
        for (String url : registryUrls) {
            try (Connection c = DriverManager.getConnection(url.trim(), props);
                 Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT shard_key, jdbc_url FROM shards")) {
                Map<String, String> result = new LinkedHashMap<>();
                while (rs.next()) {
                    result.put(rs.getString(1).trim(), rs.getString(2));
                }
                return result;
            } catch (SQLException e) {
                last = e;
            }
        }
        throw new IllegalStateException("No shard registry node is available", last);
    }

    private Map<String, String> loadFromFile(){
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
        return result;
    }
}
