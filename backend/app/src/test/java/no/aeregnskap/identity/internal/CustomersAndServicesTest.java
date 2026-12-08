package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Fase B1 og B2: kunder og tjenester, med vekt på tilgang mellom foretak, validering og MVA-koder. */
class CustomersAndServicesTest extends BusinessTestSupport {

    private static final String CUSTOMERS = "/api/v1/customers";
    private static final String SERVICES = "/api/v1/services";

    @AfterEach
    void flagsOn() throws SQLException {
        setFlag("kunder", "ALL");
        setFlag("tjenester", "ALL");
    }

    static Map<String, Object> business(String name, String org) {
        Map<String, Object> m = new HashMap<>();
        m.put("kind", "BUSINESS");
        m.put("name", name);
        m.put("orgNumber", org);
        m.put("email", "faktura@kunde.example");
        m.put("delivery", "EHF");
        m.put("paymentTermsDays", 30);
        return m;
    }

    @Test
    void kunderKreverGodkjentForetak() {
        ApiClient anonymous = client();
        assertThat(anonymous.get(CUSTOMERS).status()).isEqualTo(401);
        ApiClient pending = registerWithTotp().client();
        assertThat(pending.get(CUSTOMERS).code()).isEqualTo("COMPANY_NOT_APPROVED");
        assertThat(pending.post(CUSTOMERS, business("X", "999000029")).status()).isEqualTo(403);
        assertThat(pending.get(SERVICES).status()).isEqualTo(403);
    }

    @Test
    void opprettEndreOgArkiverKunde() throws SQLException {
        Owner a = approvedOwner();
        var created = a.api().post(CUSTOMERS, business("  Frogn kommune ", "964 948 798"));
        assertThat(created.status()).isEqualTo(201);
        String id = created.json().get("id").asString();
        assertThat(created.json().get("name").asString()).isEqualTo("Frogn kommune");
        assertThat(created.json().get("orgNumber").asString()).isEqualTo("964948798");
        assertThat(created.json().get("peppolId").asString()).isEqualTo("0192:964948798");
        assertThat(created.json().get("version").asInt()).isZero();

        assertThat(a.api().get(CUSTOMERS).json().size()).isEqualTo(1);

        var change = business("Frogn kommune", "964948798");
        change.put("reference", "Ansvar 1234");
        change.put("version", 0);
        var updated = a.api().put(CUSTOMERS + "/" + id, change);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.json().get("reference").asString()).isEqualTo("Ansvar 1234");
        assertThat(updated.json().get("version").asInt()).isEqualTo(1);

        // Samme versjon igjen = noen andre har endret i mellomtiden
        assertThat(a.api().put(CUSTOMERS + "/" + id, change).code()).isEqualTo("STALE_VERSION");

        assertThat(a.api().post(CUSTOMERS, business("Dobbel", "964948798")).code()).isEqualTo("CUSTOMER_EXISTS");

        var archived = a.api().post(CUSTOMERS + "/" + id + "/archive");
        assertThat(archived.json().get("archived").asBoolean()).isTrue();
        assertThat(a.api().get(CUSTOMERS).json().size()).isZero();
        assertThat(a.api().get(CUSTOMERS + "?archived=true").json().size()).isEqualTo(1);
        change.put("version", archived.json().get("version").asInt());
        assertThat(a.api().put(CUSTOMERS + "/" + id, change).code()).isEqualTo("CUSTOMER_ARCHIVED");
        assertThat(a.api().post(CUSTOMERS + "/" + id + "/restore").json().get("archived").asBoolean()).isFalse();
        assertThat(a.api().get(CUSTOMERS).json().size()).isEqualTo(1);

        try (var c = ownerConnection();
             var ps = c.prepareStatement("SELECT array_agg(event_type ORDER BY id) FROM audit_log WHERE company_id = ? AND event_type LIKE 'CUSTOMER_%'")) {
            ps.setObject(1, a.companyId());
            try (var rs = ps.executeQuery()) {
                rs.next();
                assertThat((String[]) rs.getArray(1).getArray())
                    .containsExactly("CUSTOMER_CREATED", "CUSTOMER_UPDATED", "CUSTOMER_ARCHIVED", "CUSTOMER_RESTORED");
            }
        }
    }

    @Test
    void kundeSlaasOppIEnhetsregisteret() throws SQLException {
        ApiClient c = approvedOwner().api();
        var found = c.post(CUSTOMERS + "/lookup", Map.of("orgNumber", "999 000 053"));
        assertThat(found.json().get("name").asString()).isEqualTo("Eksempel AS");
        assertThat(found.json().get("addressLine").asString()).isEqualTo("Eksempelveien 1");
        assertThat(c.post(CUSTOMERS + "/lookup", Map.of("orgNumber", "964948798")).status()).isEqualTo(404);
        assertThat(c.post(CUSTOMERS + "/lookup", Map.of("orgNumber", "123456789")).code()).isEqualTo("INVALID_ORG_NUMBER");
        assertThat(client().post(CUSTOMERS + "/lookup", Map.of("orgNumber", "999000053")).status()).isIn(401, 403);
    }

    @Test
    void kundeValideres() throws SQLException {
        ApiClient c = approvedOwner().api();
        assertThat(c.post(CUSTOMERS, business("A", "123456789")).code()).isEqualTo("INVALID_ORG_NUMBER");
        assertThat(c.post(CUSTOMERS, business("", "964948798")).code()).isEqualTo("INVALID_NAME");
        var ehfWithoutOrg = business("B", null);
        assertThat(c.post(CUSTOMERS, ehfWithoutOrg).code()).isEqualTo("EHF_NEEDS_ORG_NUMBER");
        var person = business("Ola", "964948798");
        person.put("kind", "PERSON");
        assertThat(c.post(CUSTOMERS, person).code()).isEqualTo("INVALID_ORG_NUMBER");
        person.put("orgNumber", null);
        person.put("delivery", "EMAIL");
        person.put("email", null);
        assertThat(c.post(CUSTOMERS, person).status()).as("e-post kan legges til senere").isEqualTo(201);
        person.put("email", "ola@example.no");
        person.put("paymentTermsDays", 365);
        assertThat(c.post(CUSTOMERS, person).code()).isEqualTo("INVALID_TERMS");
        person.put("paymentTermsDays", 14);
        var ok = c.post(CUSTOMERS, person);
        assertThat(ok.status()).isEqualTo(201);
        assertThat(ok.json().get("peppolId").isNull()).isTrue();
    }

    @Test
    void etForetakSerAldriEtAnnetsKunderEllerTjenester() throws SQLException {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        String customer = a.api().post(CUSTOMERS, business("Kunde hos A", "964948798")).json().get("id").asString();
        String service = a.api().post(SERVICES, Map.of("name", "PT", "unit", "time", "unitPrice", "620", "vatCode", "3"))
            .json().get("id").asString();

        // Via API: B finner ingenting, kan ikke endre eller arkivere
        assertThat(b.api().get(CUSTOMERS).json().size()).isZero();
        assertThat(b.api().get(SERVICES).json().size()).isZero();
        assertThat(b.api().get(CUSTOMERS + "/" + customer).status()).isEqualTo(404);
        var change = business("Kapret", "964948798");
        change.put("version", 0);
        assertThat(b.api().put(CUSTOMERS + "/" + customer, change).status()).isEqualTo(404);
        assertThat(b.api().post(CUSTOMERS + "/" + customer + "/archive").status()).isEqualTo(404);
        assertThat(b.api().post(CUSTOMERS + "/" + customer + "/restore").status()).isEqualTo(404);
        assertThat(b.api().put(SERVICES + "/" + service,
            Map.of("name", "X", "unit", "stk", "unitPrice", "1", "vatCode", "3", "version", 0)).status()).isEqualTo(404);
        assertThat(b.api().post(SERVICES + "/" + service + "/archive").status()).isEqualTo(404);
        // Samme org.nr. hos B er lov (hvert foretak har sine egne kunder)
        assertThat(b.api().post(CUSTOMERS, business("Kunde hos B", "964948798")).status()).isEqualTo(201);

        // A sin kunde er uendret
        var mine = a.api().get(CUSTOMERS + "/" + customer).json();
        assertThat(mine.get("name").asString()).isEqualTo("Kunde hos A");
        assertThat(mine.get("archived").asBoolean()).isFalse();

        // Direkte i databasen som appens bruker: RLS skjuler radene og stopper innsetting for andre
        UUID customerId = UUID.fromString(customer);
        assertThat(countAs(a.companyId(), "customers", customerId)).isEqualTo(1);
        assertThat(countAs(b.companyId(), "customers", customerId)).isZero();
        assertThat(countAs(b.companyId(), "services", UUID.fromString(service))).isZero();
        assertThatThrownBy(() -> {
            try (var c = appConnection()) {
                c.setAutoCommit(false);
                try (var set = c.prepareStatement("SELECT set_config('app.company_id', ?, true)")) {
                    set.setString(1, b.companyId().toString());
                    set.execute();
                }
                try (var ps = c.prepareStatement(
                        "INSERT INTO customers (company_id, kind, name, delivery, email) VALUES (?, 'PERSON', 'x', 'EMAIL', 'x@y.no')")) {
                    ps.setObject(1, a.companyId());
                    ps.executeUpdate();
                }
            }
        }).hasMessageContaining("row-level security");
        assertThatThrownBy(() -> {
            try (var c = appConnection(); var ps = c.prepareStatement("DELETE FROM customers")) {
                ps.executeUpdate();
            }
        }).hasMessageContaining("permission denied");
    }

    @Test
    void tjenesterFaarRiktigMvaKodeOgKonto() throws SQLException {
        ApiClient c = approvedOwner().api();
        var pt = c.post(SERVICES, Map.of("name", "Personlig trening", "unit", "time", "unitPrice", "1 200,50", "vatCode", "3"));
        assertThat(pt.status()).isEqualTo(201);
        assertThat(pt.json().get("unitPrice").decimalValue()).isEqualByComparingTo("1200.50");
        assertThat(pt.json().get("revenueAccount").asString()).isEqualTo("3000");
        assertThat(pt.json().get("vatLabel").asString()).isEqualTo("25 %");

        var exempt = c.post(SERVICES, Map.of("name", "Seniortrim", "unit", "time", "unitPrice", "900", "vatCode", "6"));
        assertThat(exempt.json().get("revenueAccount").asString()).isEqualTo("3200");
        assertThat(exempt.json().get("vatLabel").asString()).isEqualTo("Unntatt");

        var zero = c.post(SERVICES, Map.of("name", "Eksport", "unit", "stk", "unitPrice", "100", "vatCode", "5"));
        assertThat(zero.json().get("revenueAccount").asString()).isEqualTo("3100");
        assertThat(zero.json().get("vatLabel").asString()).isEqualTo("0 % (fritatt)");

        assertThat(c.post(SERVICES, Map.of("name", "X", "unit", "time", "unitPrice", "-5", "vatCode", "3")).code()).isEqualTo("INVALID_PRICE");
        assertThat(c.post(SERVICES, Map.of("name", "X", "unit", "time", "unitPrice", "1,234", "vatCode", "3")).code()).isEqualTo("INVALID_PRICE");
        assertThat(c.post(SERVICES, Map.of("name", "X", "unit", "time", "unitPrice", "1e3", "vatCode", "3")).code()).isEqualTo("INVALID_PRICE");
        assertThat(c.post(SERVICES, Map.of("name", "X", "unit", "liter", "unitPrice", "5", "vatCode", "3")).code()).isEqualTo("INVALID_UNIT");
        assertThat(c.post(SERVICES, Map.of("name", "X", "unit", "time", "unitPrice", "5", "vatCode", "25")).code()).isEqualTo("INVALID_VAT_CODE");

        String id = pt.json().get("id").asString();
        var updated = c.put(SERVICES + "/" + id, Map.of("name", "PT", "unit", "time", "unitPrice", "650", "vatCode", "6", "version", 0));
        assertThat(updated.json().get("revenueAccount").asString()).isEqualTo("3200");
        assertThat(c.get(SERVICES).json().size()).isEqualTo(3);
    }

    @Test
    void funksjonsbryterSkjulerKunder() throws SQLException {
        ApiClient c = approvedOwner().api();
        setFlag("kunder", "OFF");
        assertThat(c.get(CUSTOMERS).code()).isEqualTo("FEATURE_UNAVAILABLE");
        assertThat(c.get(CUSTOMERS).status()).isEqualTo(404);
        assertThat(c.get(SERVICES).status()).isEqualTo(200);
        assertThat(c.get("/api/v1/company/features").json().get("customers").asBoolean()).isFalse();
        setFlag("kunder", "ALL");
        assertThat(c.get(CUSTOMERS).status()).isEqualTo(200);
        assertThat(c.get("/api/v1/company/features").json().get("customers").asBoolean()).isTrue();
    }

    @Test
    void skissesiderErAvTilDriftSlårDemPå() throws SQLException {
        var api = approvedOwner().api();
        var pages = java.util.List.of("recurringInvoices", "timesheets", "driving", "yearEnd", "notifications");
        var before = api.get("/api/v1/company/features").json();
        assertThat(pages).allSatisfy(page -> assertThat(before.get(page).asBoolean()).as(page).isFalse());
        assertThat(before.get("deadlines").asBoolean()).as("har ekte data og krever ikke DEMO_PAGES").isTrue();
        setFlag("kjoring", "ALL");
        try {
            var after = api.get("/api/v1/company/features").json();
            assertThat(after.get("driving").asBoolean()).isTrue();
            assertThat(after.get("timesheets").asBoolean()).isFalse();
        } finally {
            setFlag("kjoring", "OFF");
        }
    }
}
