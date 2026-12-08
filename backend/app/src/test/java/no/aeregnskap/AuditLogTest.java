package no.aeregnskap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Revisjonssporet kan bare skrives til, aldri endres, og hash-kjeden avslører endringer.
 */
class AuditLogTest extends PostgresIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void radeneDannerEnKjede() {
        long first = insert("TEST_KJEDE");
        long second = insert("TEST_KJEDE");

        assertThat(second).isEqualTo(first + 1);
        byte[] firstHash = jdbc.sql("SELECT hash FROM audit_log WHERE id = ?").param(first).query(byte[].class).single();
        byte[] secondPrev = jdbc.sql("SELECT prev_hash FROM audit_log WHERE id = ?").param(second).query(byte[].class).single();
        assertThat(secondPrev).isEqualTo(firstHash);
        assertThat(verify()).isNull();
    }

    @Test
    void databasenBestemmerIdTidOgHash() {
        long id = jdbc.sql("""
                INSERT INTO audit_log (id, occurred_at, event_type, prev_hash, hash)
                VALUES (999999, '2000-01-01', 'TEST_FORFALSKET', '\\x00', '\\x00')
                RETURNING id""").query(Long.class).single();
        assertThat(id).isNotEqualTo(999999);
        assertThat(jdbc.sql("SELECT occurred_at > now() - interval '1 minute' FROM audit_log WHERE id = ?")
            .param(id).query(Boolean.class).single()).isTrue();
        assertThat(verify()).isNull();
    }

    @Test
    void appenKanIkkeEndreEllerSlette() {
        long id = insert("TEST_ENDRING");
        assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET details = '{}' WHERE id = ?").param(id).update())
            .rootCause().hasMessageContaining("permission denied");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log WHERE id = ?").param(id).update())
            .rootCause().hasMessageContaining("permission denied");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE audit_log").update())
            .rootCause().hasMessageContaining("permission denied");
    }

    @Test
    void hellerIkkeEierenKanEndreEllerSlette() throws SQLException {
        long id = insert("TEST_EIER");
        try (Connection owner = ownerConnection(); var st = owner.createStatement()) {
            for (String sql : List.of(
                    "UPDATE audit_log SET details = '{}' WHERE id = " + id,
                    "DELETE FROM audit_log WHERE id = " + id,
                    "TRUNCATE audit_log")) {
                assertThatThrownBy(() -> st.execute(sql)).as(sql).hasMessageContaining("kan ikke endres eller slettes");
            }
        }
    }

    @Test
    void endringForbiTriggerenOppdagesAvKjeden() throws SQLException {
        long id = insert("TEST_MANIPULERT");
        try (Connection owner = ownerConnection()) {
            owner.setAutoCommit(false);
            try (var st = owner.createStatement()) {
                // Simulerer en angriper med eierrettigheter. Rulles tilbake etterpå.
                st.execute("ALTER TABLE audit_log DISABLE TRIGGER audit_log_no_update_delete");
                st.execute("UPDATE audit_log SET details = '{\"endret\": true}' WHERE id = " + id);
                try (var rs = st.executeQuery("SELECT audit_log_verify()")) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(id);
                }
            } finally {
                owner.rollback();
            }
        }
        assertThat(verify()).isNull();
    }

    @Test
    void kjedenHolderVedSamtidigeSkrivinger() throws Exception {
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> jobs = new java.util.ArrayList<>();
            for (int i = 0; i < 80; i++) {
                jobs.add(pool.submit(() -> insert("TEST_SAMTIDIG")));
            }
            for (Future<?> job : jobs) {
                job.get();
            }
        }
        assertThat(verify()).isNull();
    }

    private long insert(String eventType) {
        return jdbc.sql("INSERT INTO audit_log (event_type, details) VALUES (?, '{\"test\": 1}'::jsonb) RETURNING id")
            .param(eventType).query(Long.class).single();
    }

    private Long verify() {
        return jdbc.sql("SELECT audit_log_verify()").query((rs, n) -> rs.getObject(1, Long.class)).list().getFirst();
    }
}
