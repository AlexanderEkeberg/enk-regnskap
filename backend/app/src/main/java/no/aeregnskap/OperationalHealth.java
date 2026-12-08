package no.aeregnskap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration(proxyBeanMethods = false)
class OperationalHealth {

    @Bean
    HealthIndicator outbox(JdbcClient jdbc, Clock clock) {
        return () -> {
            try {
                return jdbc.sql("""
                    SELECT count(*) AS pending, min(created_at) FILTER (WHERE available_at <= now()) AS oldest
                    FROM outbox WHERE processed_at IS NULL
                    """).query((row, n) -> {
                        long pending = row.getLong("pending");
                        var oldest = row.getTimestamp("oldest");
                        boolean stalled = oldest != null && oldest.toInstant().plus(Duration.ofMinutes(15)).isBefore(clock.instant());
                        return (stalled || pending > 100 ? Health.down() : Health.up())
                            .withDetail("pending", pending).withDetail("stalled", stalled).build();
                    }).single();
            } catch (RuntimeException ignored) {
                return Health.down().build();
            }
        };
    }

    @Bean
    HealthIndicator backup(@Value("${regnskap.monitoring.backup-marker:}") String marker, Clock clock) {
        return () -> backupStatus(marker, clock.instant());
    }

    static Health backupStatus(String marker, Instant now) {
        if (marker.isBlank() || !Files.isRegularFile(Path.of(marker))) {
            return Health.down().withDetail("state", "missing").build();
        }
        try {
            Instant last = Files.getLastModifiedTime(Path.of(marker)).toInstant();
            boolean stale = last.isAfter(now) || last.plus(Duration.ofHours(26)).isBefore(now);
            return (stale ? Health.down() : Health.up()).withDetail("lastSuccessful", last.toString()).build();
        } catch (IOException | SecurityException ignored) {
            return Health.down().withDetail("state", "unreadable").build();
        }
    }
}
