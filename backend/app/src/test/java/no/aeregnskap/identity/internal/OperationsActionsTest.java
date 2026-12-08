package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import no.aeregnskap.platform.SystemNotices;

/**
 * Drift steg 2: handlingene går gjennom smale databasefunksjoner med driftsrollen.
 * Testene kaller dem direkte (driftsinnlogging krever passkey) og sjekker virkningen for brukeren over HTTP.
 */
class OperationsActionsTest extends BusinessTestSupport {

    @Autowired
    SystemNotices notices;

    @Test
    void sperringLoggerUtOgStopperInnloggingTilDenOppheves() throws SQLException {
        Owner owner = approvedOwner();
        UUID operator = createOperator();
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(200);

        call(operator, "SELECT operations_set_blocked(?, ?, true)", owner.orgNumber());
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(401);
        var again = client().post("/api/v1/auth/login", Map.of("email", owner.account().email(), "password", PASSWORD));
        assertThat(again.next()).isNotEqualTo("SECOND_FACTOR");
        assertThat(events(owner.companyId())).contains("ACCOUNT_BLOCKED");
        assertThatThrownBy(() -> call(operator, "SELECT operations_set_blocked(?, ?, true)", owner.orgNumber()))
            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23514"));

        call(operator, "SELECT operations_set_blocked(?, ?, false)", owner.orgNumber());
        loginWith(client(), owner.account());
        assertThat(events(owner.companyId())).contains("ACCOUNT_UNBLOCKED");
    }

    @Test
    void loggUtOveraltOgLåsOppVirkerBareForEierenAvForetaket() throws SQLException {
        Owner owner = approvedOwner();
        Owner other = approvedOwner();
        UUID operator = createOperator();

        call(operator, "SELECT operations_revoke_sessions(?, ?)", owner.orgNumber());
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(401);
        assertThat(other.api().get("/api/v1/company").status()).isEqualTo(200);

        try (var c = ownerConnection(); var ps = c.prepareStatement(
                "UPDATE users SET locked_until = now() + interval '15 minutes' FROM companies WHERE companies.owner_user_id = users.id AND org_number = ?")) {
            ps.setString(1, owner.orgNumber());
            assertThat(ps.executeUpdate()).isEqualTo(1);
        }
        call(operator, "SELECT operations_unlock(?, ?)", owner.orgNumber());
        loginWith(client(), owner.account());
        assertThatThrownBy(() -> call(operator, "SELECT operations_unlock(?, ?)", owner.orgNumber()))
            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23514"));
        assertThat(events(owner.companyId())).contains("SESSIONS_REVOKED", "ACCOUNT_UNLOCKED");
        assertThat(events(other.companyId())).isEmpty();
    }

    @Test
    void bareAktivDriftskontoKanBrukeFunksjonene() throws SQLException {
        Owner owner = approvedOwner();
        UUID user = createCompany("Vanlig bruker").ownerUserId();
        for (String sql : new String[] {"SELECT operations_set_blocked(?, ?, true)", "SELECT operations_unlock(?, ?)",
                "SELECT operations_revoke_sessions(?, ?)"}) {
            assertThatThrownBy(() -> call(user, sql, owner.orgNumber()))
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(200);
        // Appens egen databasebruker kan ikke kalle driftsfunksjonene
        try (var c = appConnection(); var ps = c.prepareStatement("SELECT operations_revoke_sessions(?, ?)")) {
            ps.setObject(1, createOperator());
            ps.setString(2, owner.orgNumber());
            assertThatThrownBy(ps::execute)
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test
    void driftSerTellereMenAldriEpostPassordFakturaerEllerPayload() throws SQLException {
        approvedOwner();
        try (var c = operationsConnection(); var st = c.createStatement()) {
            var columns = new ArrayList<String>();
            try (var rs = st.executeQuery("SELECT * FROM operations_accounts")) {
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    columns.add(rs.getMetaData().getColumnName(i));
                }
            }
            assertThat(columns).doesNotContain("email", "password_hash", "full_name", "owner_user_id");
            for (String sql : new String[] {"SELECT * FROM operations_security_stats", "SELECT * FROM operations_delivery_stats",
                    "SELECT * FROM operations_failed_deliveries", "SELECT * FROM operations_outbox",
                    "SELECT * FROM operations_outbox_stats", "SELECT maintenance, banner FROM system_settings",
                    "SELECT count(*) FROM flyway_schema_history WHERE success"}) {
                st.executeQuery(sql).close();
            }
            for (String sql : new String[] {"SELECT email FROM users", "SELECT * FROM invoice_deliveries",
                    "SELECT * FROM invoices", "SELECT payload FROM outbox", "SELECT * FROM spring_session",
                    "SELECT script FROM flyway_schema_history", "SELECT * FROM audit_log",
                    "UPDATE outbox SET available_at = now()", "UPDATE users SET status = 'DISABLED'"}) {
                assertThatThrownBy(() -> st.execute(sql))
                    .as(sql).isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
            }
            assertThatThrownBy(() -> st.execute(
                    "SELECT record_operations_event('" + createOperator() + "', NULL, 'LOGIN_SUCCEEDED', '{}'::jsonb)"))
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test
    void vanligeBrukereFaarIkkeDriftsloggen() throws SQLException {
        Owner owner = approvedOwner();
        for (String path : new String[] {"/api/v1/operations", "/api/v1/operations/events", "/api/v1/operations/events?category=accounts&before=10"}) {
            assertThat(owner.account().client().get(path).status()).as(path).isEqualTo(403);
            assertThat(client().get(path).status()).as(path).isIn(401, 403);
        }
    }

    @Test
    void driftSerSoekerensNavnOgEpostBareMensKontoenVenter() throws SQLException {
        Owner approved = approvedOwner();
        Account applicant = registerWithTotp();
        String org = demoOrgNumber();
        assertThat(applicant.client().post("/api/v1/company/onboarding", Map.of("orgNumber", org)).status()).isEqualTo(201);
        try (var c = operationsConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT org_number, email FROM operations_pending_applicants")) {
            var seen = new java.util.HashMap<String, String>();
            while (rs.next()) {
                seen.put(rs.getString(1), rs.getString(2));
            }
            assertThat(seen).containsEntry(org, applicant.email()).doesNotContainKey(approved.orgNumber());
        }
        try (var c = ownerConnection(); var ps = c.prepareStatement("UPDATE companies SET approval_status = 'APPROVED' WHERE org_number = ?")) {
            ps.setString(1, org);
            ps.executeUpdate();
        }
        try (var c = operationsConnection(); var ps = c.prepareStatement("SELECT count(*) FROM operations_pending_applicants WHERE org_number = ?")) {
            ps.setString(1, org);
            try (var rs = ps.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void vedlikeholdsmodusStengerForBrukereMenIkkeForInnloggingsstatus() throws SQLException {
        Owner owner = approvedOwner();
        try (var app = appConnection(); var st = app.createStatement()) {
            assertThatThrownBy(() -> st.execute("UPDATE system_settings SET maintenance = true"))
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
        setMaintenance(true, "Oppdatering søndag kl. 22–23.");
        try {
            var blocked = owner.api().get("/api/v1/company");
            assertThat(blocked.status()).isEqualTo(503);
            assertThat(blocked.code()).isEqualTo("MAINTENANCE");
            var status = owner.api().get("/api/v1/auth/status");
            assertThat(status.status()).isEqualTo(200);
            assertThat(status.json().get("maintenance").asBoolean()).isTrue();
            assertThat(status.json().get("banner").asString()).isEqualTo("Oppdatering søndag kl. 22–23.");
        } finally {
            setMaintenance(false, null);
        }
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(200);
    }

    @Test
    void proevNaaFlytterBareTidspunktetForNesteForsoek() throws SQLException {
        Owner owner = approvedOwner();
        UUID operator = createOperator();
        long id;
        try (var c = ownerConnection(); var ps = c.prepareStatement("""
                INSERT INTO outbox (event_type, aggregate_id, company_id, attempts, last_error, available_at)
                VALUES ('TEST_UKJENT', 'x', ?, 2, 'ref-123', now() + interval '1 hour') RETURNING id""")) {
            ps.setObject(1, owner.companyId());
            try (var rs = ps.executeQuery()) {
                rs.next();
                id = rs.getLong(1);
            }
        }
        try (var c = operationsConnection(); var ps = c.prepareStatement("SELECT operations_retry_outbox(?, ?)")) {
            ps.setObject(1, operator);
            ps.setLong(2, id);
            ps.execute();
        }
        try (var c = ownerConnection(); var ps = c.prepareStatement(
                "SELECT available_at <= now(), attempts, processed_at IS NULL FROM outbox WHERE id = ?")) {
            ps.setLong(1, id);
            try (var rs = ps.executeQuery()) {
                rs.next();
                assertThat(rs.getBoolean(1)).isTrue();
                assertThat(rs.getInt(2)).isEqualTo(2);
            }
            // Ryddes, så utboksjobben ikke prøver den ukjente testhendelsen
            c.createStatement().execute("UPDATE outbox SET processed_at = now() WHERE id = " + id);
        }
        assertThat(events(owner.companyId())).contains("OUTBOX_RETRIED");
    }

    private void setMaintenance(boolean on, String banner) throws SQLException {
        try (var c = operationsConnection(); var ps = c.prepareStatement("UPDATE system_settings SET maintenance = ?, banner = ?")) {
            ps.setBoolean(1, on);
            ps.setString(2, banner);
            ps.executeUpdate();
        }
        notices.invalidate();
    }

    @Test
    void slettKontoFjernerAltSomIkkeErBokfoertMenAldriRegnskap() throws SQLException {
        Owner owner = approvedOwner();
        Owner other = approvedOwner();
        UUID operator = createOperator();
        ApiClient api = owner.api();
        // Ubokført: kunde, utkast til faktura og et opplastet bilag som ikke er bokført
        String customer = customer(api);
        assertThat(api.post("/api/v1/invoices", invoice(customer)).status()).isIn(200, 201);
        assertThat(api.upload("/api/v1/vouchers", "regning.xml", "application/xml",
            "<?xml version=\"1.0\"?><Invoice/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)).status()).isEqualTo(201);

        // Appens egen databasebruker kan ikke slette dokumenter, heller ikke med flagget satt
        try (var c = appConnection(); var st = c.createStatement()) {
            c.setAutoCommit(false);
            st.execute("SELECT set_config('app.company_id', '" + owner.companyId() + "', true)");
            st.execute("SELECT set_config('app.deleting_company', '" + owner.companyId() + "', true)");
            assertThatThrownBy(() -> st.execute("DELETE FROM documents WHERE company_id = '" + owner.companyId() + "'"))
                .isInstanceOf(SQLException.class);
            c.rollback();
        }

        call(operator, "SELECT operations_delete_account(?, ?)", owner.orgNumber());
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(401);
        try (var c = ownerConnection(); var st = c.createStatement()) {
            for (String table : new String[] {"companies WHERE id", "documents WHERE company_id", "vouchers WHERE company_id",
                    "invoices WHERE company_id", "customers WHERE company_id"}) {
                try (var rs = st.executeQuery("SELECT count(*) FROM " + table + " = '" + owner.companyId() + "'")) {
                    rs.next();
                    assertThat(rs.getInt(1)).as(table).isZero();
                }
            }
            try (var rs = st.executeQuery("SELECT count(*) FROM users WHERE lower(email) = lower('" + owner.account().email() + "')")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
        assertThat(events(owner.companyId())).contains("ACCOUNT_DELETED");
        assertThat(other.api().get("/api/v1/company").status()).isEqualTo(200);
        assertThatThrownBy(() -> call(operator, "SELECT operations_delete_account(?, ?)", owner.orgNumber()))
            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("P0002"));
    }

    @Test
    void kontoMedBokfoertRegnskapKanIkkeSlettes() throws SQLException {
        Owner owner = approvedOwner();
        UUID operator = createOperator();
        ApiClient api = owner.api();
        String invoice = api.post("/api/v1/invoices", invoice(customer(api))).json().get("id").asString();
        assertThat(api.post("/api/v1/invoices/" + invoice + "/issue").status()).isEqualTo(200);

        assertThatThrownBy(() -> call(operator, "SELECT operations_delete_account(?, ?)", owner.orgNumber()))
            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("55000"));
        assertThat(owner.api().get("/api/v1/invoices/" + invoice).status()).isEqualTo(200);
        // Vanlige brukere kan ikke kalle funksjonen
        UUID user = createCompany("Vanlig bruker").ownerUserId();
        assertThatThrownBy(() -> call(user, "SELECT operations_delete_account(?, ?)", owner.orgNumber()))
            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
    }

    private static String customer(ApiClient api) {
        return api.post("/api/v1/customers", Map.of("kind", "BUSINESS", "name", "Frogn kommune", "orgNumber", "964948798",
            "email", "faktura@frogn.example", "delivery", "EMAIL", "addressLine", "Postboks 10", "postalCode", "1441",
            "city", "Drøbak")).json().get("id").asString();
    }

    private static Map<String, Object> invoice(String customer) {
        return Map.of("customerId", customer, "lines",
            java.util.List.of(Map.of("description", "Trening", "quantity", "1", "unitPrice", "500", "vatCode", "3")));
    }

    private static void call(UUID actor, String sql, String orgNumber) throws SQLException {
        try (Connection c = operationsConnection(); var ps = c.prepareStatement(sql)) {
            ps.setObject(1, actor);
            ps.setString(2, orgNumber);
            ps.execute();
        }
    }

    private static java.util.List<String> events(UUID companyId) throws SQLException {
        var list = new ArrayList<String>();
        try (var c = ownerConnection(); var ps = c.prepareStatement("SELECT event_type FROM audit_log WHERE company_id = ? AND event_type = ANY (operations_event_types()) ORDER BY id")) {
            ps.setObject(1, companyId);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getString(1));
                }
            }
        }
        return list;
    }
}
