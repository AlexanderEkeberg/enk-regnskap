package no.aeregnskap.platform.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.PostgresIntegrationTest;

/** Outboxen: hendelser skrives i transaksjon og leveres av jobben, med nytt forsøk ved feil. */
@Import(OutboxRelayTest.Handlers.class)
class OutboxRelayTest extends PostgresIntegrationTest {

    static final List<OutboxMessage> delivered = new ArrayList<>();

    @TestConfiguration(proxyBeanMethods = false)
    static class Handlers {
        @Bean
        OutboxHandler okHandler() {
            return new OutboxHandler() {
                public String eventType() { return "test.ok"; }
                public void handle(OutboxMessage m) { delivered.add(m); }
            };
        }

        @Bean
        OutboxHandler failingHandler(JdbcClient jdbc) {
            return new OutboxHandler() {
                public String eventType() { return "test.feil"; }
                public void handle(OutboxMessage m) {
                    // Databasefeil midt i mottakeren: skal ikke hindre at feilen registreres.
                    jdbc.sql("SELECT 1 / 0").query().singleRow();
                }
            };
        }
    }

    @Autowired Outbox outbox;
    @Autowired OutboxRelay relay;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void reset() {
        delivered.clear();
        // Tidligere tester kan ha lagt igjen hendelser; skyv dem ut i fremtiden.
        jdbc.sql("UPDATE outbox SET available_at = now() + interval '1 day' WHERE processed_at IS NULL").update();
    }

    @Test
    void kreverTransaksjon() {
        assertThatThrownBy(() -> outbox.publish("test.ok", "1", null, "{}"))
            .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void leverHendelse() {
        tx.executeWithoutResult(s -> outbox.publish("test.ok", "faktura-1", null, "{\"n\": 1}"));

        relay.poll();

        assertThat(delivered).singleElement().satisfies(m -> {
            assertThat(m.aggregateId()).isEqualTo("faktura-1");
            assertThat(m.payloadJson()).isEqualTo("{\"n\": 1}");
        });
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = 'faktura-1' AND processed_at IS NOT NULL")
            .query(Long.class).single()).isEqualTo(1);

        relay.poll();
        assertThat(delivered).hasSize(1);
    }

    @Test
    void feilGirNyttForsokSenere() {
        tx.executeWithoutResult(s -> {
            outbox.publish("test.feil", "feiler-1", null, null);
            outbox.publish("test.ukjent", "ukjent-1", null, null);
        });

        relay.poll();

        var rows = jdbc.sql("""
                SELECT aggregate_id, attempts, last_error, available_at > now() AS venter, processed_at
                FROM outbox WHERE aggregate_id IN ('feiler-1', 'ukjent-1') ORDER BY id""")
            .query().listOfRows();
        assertThat(rows).hasSize(2).allSatisfy(r -> {
            assertThat(r.get("attempts")).isEqualTo(1);
            assertThat(r.get("venter")).isEqualTo(true);
            assertThat(r.get("processed_at")).isNull();
        });
        assertThat((String) rows.get(0).get("last_error")).matches("[0-9a-f-]{36}");
        assertThat((String) rows.get(1).get("last_error")).matches("[0-9a-f-]{36}")
            .isNotEqualTo(rows.get(0).get("last_error"));
    }

    @Test
    void ventetidenOker() {
        assertThat(OutboxRelay.backoff(1)).hasSeconds(30);
        assertThat(OutboxRelay.backoff(2)).hasSeconds(60);
        assertThat(OutboxRelay.backoff(20)).hasSeconds(3600);
    }
}
