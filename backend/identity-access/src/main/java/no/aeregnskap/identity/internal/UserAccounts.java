package no.aeregnskap.identity.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Tabellen {@code users}. */
@Component
class UserAccounts {

    /** Etter så mange feil på rad låses kontoen midlertidig. */
    static final int MAX_FAILURES = 5;
    static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private final JdbcClient jdbc;

    UserAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    Optional<UserAccount> findByEmail(String email) {
        return jdbc.sql("SELECT * FROM users WHERE lower(email) = ?").param(normalizeEmail(email))
            .query(UserAccounts::map).optional();
    }

    Optional<UserAccount> findById(UUID id) {
        return jdbc.sql("SELECT * FROM users WHERE id = ?").param(id).query(UserAccounts::map).optional();
    }

    /** Holder brukerraden til transaksjonen er ferdig, så to endringer av innloggingsmåter ikke skjer samtidig. */
    void lockRow(UUID id) {
        jdbc.sql("SELECT id FROM users WHERE id = ? FOR UPDATE").param(id).query(UUID.class).single();
    }

    UUID create(String email, String fullName, String passwordHash) {
        return jdbc.sql("INSERT INTO users (email, full_name, password_hash) VALUES (?, ?, ?) RETURNING id")
            .params(normalizeEmail(email), fullName.trim(), passwordHash)
            .query(UUID.class).single();
    }

    /** Brukeren har valgt nytt passord. Telleren for feilforsøk nullstilles. */
    void changePassword(UUID id, String hash, Instant now) {
        jdbc.sql("UPDATE users SET password_hash = ?, failed_login_count = 0, locked_until = NULL, updated_at = ? WHERE id = ?")
            .params(hash, Timestamp.from(now), id).update();
    }

    /** Samme passord, sterkere hash. Gjør ingenting hvis passordet er byttet i mellomtiden. */
    void upgradePasswordHash(UUID id, String oldHash, String newHash) {
        jdbc.sql("UPDATE users SET password_hash = ? WHERE id = ? AND password_hash = ?").params(newHash, id, oldHash).update();
    }

    void markEmailVerified(UUID id, Instant now) {
        jdbc.sql("UPDATE users SET email_verified_at = ?, updated_at = ? WHERE id = ? AND email_verified_at IS NULL")
            .params(Timestamp.from(now), Timestamp.from(now), id).update();
    }

    /** Teller en feil. Returnerer tidspunktet kontoen er låst til hvis denne feilen utløste låsing. */
    Optional<Instant> recordFailure(UUID id, Instant now) {
        // PostgreSQL lagrer mikrosekunder; Linux gir nanosekunder. Rund av så sammenligningen under stemmer.
        Instant lockUntil = now.plus(LOCK_DURATION).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return jdbc.sql("""
                UPDATE users SET
                    locked_until = CASE WHEN failed_login_count + 1 >= ? THEN ? ELSE locked_until END,
                    failed_login_count = CASE WHEN failed_login_count + 1 >= ? THEN 0 ELSE failed_login_count + 1 END,
                    updated_at = ?
                WHERE id = ?
                RETURNING locked_until""")
            .params(MAX_FAILURES, Timestamp.from(lockUntil), MAX_FAILURES, Timestamp.from(now), id)
            .query((rs, n) -> rs.getTimestamp(1))
            .optional()
            .map(Timestamp::toInstant)
            .filter(lockUntil::equals);
    }

    void resetFailures(UUID id) {
        jdbc.sql("UPDATE users SET failed_login_count = 0, locked_until = NULL WHERE id = ? AND (failed_login_count <> 0 OR locked_until IS NOT NULL)")
            .param(id).update();
    }

    private static UserAccount map(ResultSet rs, int n) throws SQLException {
        return new UserAccount(
            rs.getObject("id", UUID.class),
            rs.getString("email"),
            rs.getString("full_name"),
            rs.getString("password_hash"),
            instant(rs.getTimestamp("email_verified_at")),
            rs.getString("role"),
            rs.getString("status"),
            rs.getInt("failed_login_count"),
            instant(rs.getTimestamp("locked_until")));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
