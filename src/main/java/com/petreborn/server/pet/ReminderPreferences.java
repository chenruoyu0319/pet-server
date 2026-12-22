package com.petreborn.server.pet;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
@Profile("postgres")
class ReminderPreferences {
    private static final Set<String> KINDS = Set.of("hunger", "cleanliness", "rest");
    private final JdbcClient jdbc;

    ReminderPreferences(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Map<String, Boolean> get(UUID userId) {
        var preferences = new LinkedHashMap<String, Boolean>();
        KINDS.forEach(kind -> preferences.put(kind, true));
        jdbc.sql("SELECT kind, enabled FROM pet_reminder_preferences WHERE user_id=?").param(userId)
            .query(rows -> {
                while (rows.next()) preferences.put(rows.getString("kind"), rows.getBoolean("enabled"));
                return preferences;
            });
        return preferences;
    }

    Preference save(UUID userId, String kind, Preference preference) {
        if (!KINDS.contains(kind) || preference.enabled() == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REMINDER", "请选择有效的提醒和开关状态");
        }
        jdbc.sql("""
            INSERT INTO pet_reminder_preferences (user_id, kind, enabled) VALUES (?, ?, ?)
            ON CONFLICT (user_id, kind) DO UPDATE SET enabled = EXCLUDED.enabled
            """).params(userId, kind, preference.enabled()).update();
        return preference;
    }

    record Preference(Boolean enabled) {}
}
