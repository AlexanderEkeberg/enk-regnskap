package no.aeregnskap.identity.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Tabellen {@code totp_secrets}. Hemmeligheten er kryptert med {@link TotpCipher}. */
@Component
class TotpSecrets {

    record Secret(byte[] secret, long lastUsedStep) {
    }

    /** @param encrypted slik den står i databasen, så bare akkurat denne kan bekreftes */
    record Pending(byte[] secret, byte[] encrypted) {
    }

    private final JdbcClient jdbc;
    private final TotpCipher cipher;

    TotpSecrets(JdbcClient jdbc, TotpCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    /** Lagrer en ny, ubekreftet hemmelighet. En bekreftet beholdes og virker til den nye er bekreftet. */
    void savePending(UUID userId, byte[] secret, Instant now) {
        jdbc.sql("""
                INSERT INTO totp_secrets (user_id, pending_encrypted, key_version, created_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET pending_encrypted = EXCLUDED.pending_encrypted""")
            .params(userId, cipher.encrypt(secret), TotpCipher.KEY_VERSION, Timestamp.from(now))
            .update();
    }

    Optional<Pending> findPending(UUID userId) {
        return jdbc.sql("SELECT pending_encrypted FROM totp_secrets WHERE user_id = ? AND pending_encrypted IS NOT NULL")
            .param(userId)
            .query((rs, n) -> new Pending(cipher.decrypt(rs.getBytes(1)), rs.getBytes(1)))
            .optional();
    }

    /** Den bekreftede hemmeligheten som brukes ved innlogging. */
    Optional<Secret> findConfirmed(UUID userId) {
        return jdbc.sql("SELECT secret_encrypted, last_used_step FROM totp_secrets WHERE user_id = ? AND confirmed_at IS NOT NULL")
            .param(userId)
            .query((rs, n) -> new Secret(cipher.decrypt(rs.getBytes(1)), rs.getLong(2)))
            .optional();
    }

    boolean hasConfirmed(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM totp_secrets WHERE user_id = ? AND confirmed_at IS NOT NULL")
            .param(userId).query(Long.class).single() > 0;
    }

    /** Tar den nye hemmeligheten i bruk. Returnerer false hvis oppsettet ble startet på nytt i mellomtiden. */
    boolean confirm(UUID userId, Pending pending, long usedStep, Instant now) {
        return jdbc.sql("""
                UPDATE totp_secrets SET secret_encrypted = pending_encrypted, pending_encrypted = NULL,
                    key_version = ?, confirmed_at = ?, last_used_step = ?
                WHERE user_id = ? AND pending_encrypted = ?""")
            .params(TotpCipher.KEY_VERSION, Timestamp.from(now), usedStep, userId, pending.encrypted()).update() == 1;
    }

    /** Markerer steget som brukt. Returnerer false hvis en annen forespørsel allerede brukte det. */
    boolean markUsed(UUID userId, long step) {
        return jdbc.sql("UPDATE totp_secrets SET last_used_step = ? WHERE user_id = ? AND last_used_step < ?")
            .params(step, userId, step).update() == 1;
    }
}
