package no.aeregnskap.identity.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Enheter brukeren har logget inn fra. Bare en hash av enhetens cookie lagres. */
@Component
class KnownDevices {

    enum Result { KNOWN, NEW, FIRST_DEVICE }

    private final JdbcClient jdbc;

    KnownDevices(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Result register(UUID userId, String deviceToken, String userAgent, Instant now) {
        String hash = Crypto.sha256Hex("device:" + deviceToken);
        int updated = jdbc.sql("UPDATE known_devices SET last_seen_at = ? WHERE user_id = ? AND device_hash = ?")
            .params(Timestamp.from(now), userId, hash).update();
        if (updated == 1) {
            return Result.KNOWN;
        }
        boolean first = jdbc.sql("SELECT count(*) FROM known_devices WHERE user_id = ?")
            .param(userId).query(Long.class).single() == 0;
        jdbc.sql("""
                INSERT INTO known_devices (user_id, device_hash, user_agent, first_seen_at, last_seen_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (user_id, device_hash) DO NOTHING""")
            .params(userId, hash, truncate(userAgent), Timestamp.from(now), Timestamp.from(now)).update();
        return first ? Result.FIRST_DEVICE : Result.NEW;
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() <= 300 ? s : s.substring(0, 300);
    }
}
