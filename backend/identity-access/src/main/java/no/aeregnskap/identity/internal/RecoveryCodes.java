package no.aeregnskap.identity.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ti engangskoder (XXXXX-XXXXX, ca. 50 bit hver) som vises én gang. Lagres som SHA-256: kodene er
 * tilfeldige og lange nok til at en treg passord-hash ikke trengs.
 */
@Component
class RecoveryCodes {

    static final int COUNT = 10;

    /** 15 tegn gir ca. 74 bit. Koder laget før dette har 10 tegn og virker fortsatt. */
    private static final int LENGTH = 15;
    private static final int OLD_LENGTH = 10;

    private final JdbcClient jdbc;
    private final CodeHasher hasher;

    RecoveryCodes(JdbcClient jdbc, CodeHasher hasher) {
        this.jdbc = jdbc;
        this.hasher = hasher;
    }

    /**
     * Koder fra før HMAC ble innført er lagret som ren SHA-256. De pakkes inn i HMAC ved oppstart,
     * så brukerne slipper å lage nye.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void protectOldCodes() {
        jdbc.sql("SELECT id, code_hash FROM recovery_codes WHERE code_hash NOT LIKE 'v2:%' FOR UPDATE")
            .query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getString(2))).list()
            .forEach(row -> jdbc.sql("UPDATE recovery_codes SET code_hash = ? WHERE id = ?")
                .params(hasher.hash(row.getValue()), row.getKey()).update());
    }

    /** Sletter gamle koder og lager nye. Returnerer kodene i klartekst (vises bare nå). */
    @Transactional
    List<String> regenerate(UUID userId, Instant now) {
        jdbc.sql("DELETE FROM recovery_codes WHERE user_id = ?").param(userId).update();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            String raw = Crypto.randomCode(LENGTH);
            codes.add(raw.substring(0, 5) + "-" + raw.substring(5, 10) + "-" + raw.substring(10));
            jdbc.sql("INSERT INTO recovery_codes (user_id, code_hash, created_at) VALUES (?, ?, ?)")
                .params(userId, hash(raw), Timestamp.from(now)).update();
        }
        return codes;
    }

    /** Bruker en kode. Returnerer true hvis den fantes og ikke var brukt. */
    boolean consume(UUID userId, String code, Instant now) {
        if (code == null) {
            return false;
        }
        String normalized = code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (normalized.length() != LENGTH && normalized.length() != OLD_LENGTH) {
            return false;
        }
        return jdbc.sql("""
                UPDATE recovery_codes SET used_at = ?
                WHERE user_id = ? AND code_hash = ? AND used_at IS NULL""")
            .params(Timestamp.from(now), userId, hash(normalized)).update() == 1;
    }

    int remaining(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NULL")
            .param(userId).query(Long.class).single().intValue();
    }

    private String hash(String normalized) {
        return hasher.hash(Crypto.sha256Hex("recovery:" + normalized));
    }
}
