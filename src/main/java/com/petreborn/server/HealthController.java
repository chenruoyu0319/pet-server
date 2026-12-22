package com.petreborn.server;

import java.sql.SQLException;
import java.util.Map;
import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final ObjectProvider<DataSource> database;
    private final Environment environment;

    public HealthController(ObjectProvider<DataSource> database, Environment environment) {
        this.database = database;
        this.environment = environment;
    }

    @GetMapping("/api/v1/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }

    @GetMapping("/api/v1/ready")
    public ResponseEntity<Map<String, String>> ready() {
        if (!environment.matchesProfiles("postgres")) return ResponseEntity.ok(health());
        DataSource source = database.getIfAvailable();
        if (source != null) {
            try (var connection = source.getConnection()) {
                if (connection.isValid(2)) return ResponseEntity.ok(health());
            } catch (SQLException unavailable) {
                // The next probe will retry the database; keep the response free of connection details.
            }
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN"));
    }
}
