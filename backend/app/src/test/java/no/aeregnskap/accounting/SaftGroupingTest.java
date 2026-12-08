package no.aeregnskap.accounting;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import no.aeregnskap.PostgresIntegrationTest;

class SaftGroupingTest extends PostgresIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void alleKontoerHarEnKodeSomFinnesINæringsspesifikasjonen() throws Exception {
        var accounts = jdbc.sql("SELECT number FROM accounts").query(String.class).list();
        assertThat(SaftExport.GROUPINGS.keySet()).containsExactlyInAnyOrderElementsOf(accounts);
        try (var in = getClass().getResourceAsStream("/saft/naeringsspesifikasjon.csv")) {
            var official = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().skip(1).map(l -> l.split(";"))
                .map(c -> new SaftExport.Grouping(c[0], c[3])).collect(Collectors.toSet());
            assertThat(official).hasSizeGreaterThan(400).containsAll(SaftExport.GROUPINGS.values());
        }
    }
}
