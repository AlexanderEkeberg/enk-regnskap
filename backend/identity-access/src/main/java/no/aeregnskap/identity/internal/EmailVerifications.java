package no.aeregnskap.identity.internal;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 6-sifrede koder for å bekrefte e-post. Bare hashen lagres. */
@Component
class EmailVerifications {

    static final Duration VALIDITY = Duration.ofMinutes(15);
    static final int MAX_ATTEMPTS = 5;
    static final Duration RESEND_INTERVAL = Duration.ofSeconds(60);

    enum Result { OK, INVALID, EXPIRED, TOO_MANY_ATTEMPTS }

    private final JdbcClient jdbc;
    private final CodeHasher hasher;

    EmailVerifications(JdbcClient jdbc, CodeHasher hasher) {
        this.jdbc = jdbc;
        this.hasher = hasher;
    }

    /** Lager ny kode og gjør tidligere koder ugyldige. Returnerer koden (sendes på e-post, lagres ikke). */
    @Transactional
    String create(UUID userId, Instant now) {
        jdbc.sql("UPDATE email_verifications SET consumed_at = ? WHERE user_id = ? AND consumed_at IS NULL")
            .params(Timestamp.from(now), userId).update();
        String code = Crypto.sixDigits();
        jdbc.sql("INSERT INTO email_verifications (user_id, code_hash, expires_at, created_at) VALUES (?, ?, ?, ?)")
            .params(userId, hash(userId, code), Timestamp.from(now.plus(VALIDITY)), Timestamp.from(now))
            .update();
        return code;
    }

    boolean recentlySent(UUID userId, Instant now) {
        return jdbc.sql("SELECT count(*) FROM email_verifications WHERE user_id = ? AND created_at > ?")
            .params(userId, Timestamp.from(now.minus(RESEND_INTERVAL))).query(Long.class).single() > 0;
    }

    @Transactional
    Result verify(UUID userId, String code, Instant now) {
        var row = jdbc.sql("""
                SELECT id, code_hash, expires_at, attempts FROM email_verifications
                WHERE user_id = ? AND consumed_at IS NULL
                ORDER BY created_at DESC LIMIT 1 FOR UPDATE""")
            .param(userId).query().listOfRows().stream().findFirst();
        if (row.isEmpty()) {
            return Result.EXPIRED;
        }
        var r = row.get();
        UUID id = (UUID) r.get("id");
        if (((Timestamp) r.get("expires_at")).toInstant().isBefore(now)) {
            return Result.EXPIRED;
        }
        if ((Integer) r.get("attempts") >= MAX_ATTEMPTS) {
            return Result.TOO_MANY_ATTEMPTS;
        }
        if (code != null && Crypto.constantTimeEquals(hash(userId, code.trim()), (String) r.get("code_hash"))) {
            jdbc.sql("UPDATE email_verifications SET consumed_at = ? WHERE id = ?").params(Timestamp.from(now), id).update();
            return Result.OK;
        }
        jdbc.sql("UPDATE email_verifications SET attempts = attempts + 1 WHERE id = ?").param(id).update();
        return Result.INVALID;
    }

    private String hash(UUID userId, String code) {
        return hasher.hash("email:" + userId + ":" + code);
    }
}
