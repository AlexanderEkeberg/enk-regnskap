package no.aeregnskap.platform;

import java.time.Clock;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Vedlikeholdsmodus og melding til alle brukere. Settes fra drift og leses av appen.
 * Holdes i minnet i fem sekunder, så hver forespørsel slipper å spørre databasen.
 */
@Service
public class SystemNotices {

    /** @param banner meldingen øverst i appen, eller {@code null} */
    public record Notice(boolean maintenance, String banner) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private Notice current = new Notice(false, null);
    private Instant expiresAt = Instant.MIN;

    SystemNotices(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public synchronized Notice current() {
        Instant now = clock.instant();
        if (!now.isBefore(expiresAt)) {
            current = jdbc.sql("SELECT maintenance, banner FROM system_settings")
                .query((rs, n) -> new Notice(rs.getBoolean(1), rs.getString(2)))
                .optional().orElse(new Notice(false, null));
            expiresAt = now.plusSeconds(5);
        }
        return current;
    }

    public synchronized void invalidate() {
        expiresAt = Instant.MIN;
    }
}
