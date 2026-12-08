package no.aeregnskap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Row Level Security: appens databasebruker ser bare rader for foretaket som er satt i
 * transaksjonen ({@code app.company_id}), og kan ikke slå av RLS.
 */
class RowLevelSecurityTest extends PostgresIntegrationTest {

    /** Tabeller med company_id som bevisst ikke har RLS. Begrunnelse står i migreringen. */
    private static final List<String> UTEN_RLS = List.of("audit_log", "outbox");

    static TestCompany a;
    static TestCompany b;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @BeforeAll
    static void toForetak() throws SQLException {
        a = createCompany("Foretak A");
        b = createCompany("Foretak B");
    }

    @Test
    void appenErBegrensetDatabasebruker() {
        var rolle = jdbc.sql("""
                SELECT current_user AS navn, rolsuper, rolbypassrls
                FROM pg_roles WHERE rolname = current_user""")
            .query((rs, n) -> List.of(rs.getString("navn"), rs.getBoolean("rolsuper"), rs.getBoolean("rolbypassrls")))
            .single();
        assertThat(rolle).containsExactly("regnskap_app", false, false);
    }

    @Test
    void utenSattForetakGirNullRader() {
        assertThat(jdbc.sql("SELECT count(*) FROM companies").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM account_approvals").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM feature_flag_companies").query(Long.class).single()).isZero();
    }

    @Test
    void serBareEgetForetak() {
        List<UUID> synlige = asCompany(a.id(), () ->
            jdbc.sql("SELECT id FROM companies").query(UUID.class).list());
        assertThat(synlige).containsExactly(a.id());
    }

    @Test
    void kanIkkeEndreAnnetForetak() {
        int endret = asCompany(a.id(), () ->
            jdbc.sql("UPDATE companies SET name = 'Hacket' WHERE id = ?").param(b.id()).update());
        assertThat(endret).isZero();
    }

    @Test
    void kanIkkeFlytteEgetForetakTilAnnenId() {
        assertThatThrownBy(() -> asCompany(a.id(), () ->
            jdbc.sql("UPDATE companies SET id = ? WHERE id = ?").params(UUID.randomUUID(), a.id()).update()))
            .rootCause().hasMessageContaining("row-level security");
    }

    @Test
    void kanIkkeOppretteForetakForAnnenIdEnnDenSatte() throws SQLException {
        TestCompany c = createCompany("Foretak C");
        assertThatThrownBy(() -> asCompany(a.id(), () -> jdbc.sql("""
                INSERT INTO companies (id, owner_user_id, org_number, name, legal_form)
                VALUES (?, ?, '999999999', 'Falsk', 'ENK')""")
            .params(UUID.randomUUID(), c.ownerUserId()).update()))
            .rootCause().hasMessageContaining("row-level security");
    }

    @Test
    void kanIkkeSlaAvRls() throws SQLException {
        try (Connection app = appConnection(); var st = app.createStatement()) {
            assertThatThrownBy(() -> st.execute("ALTER TABLE companies DISABLE ROW LEVEL SECURITY"))
                .hasMessageContaining("must be owner");
            st.execute("SET row_security = off");
            assertThatThrownBy(() -> st.executeQuery("SELECT * FROM companies"))
                .hasMessageContaining("row-level security");
        }
    }

    @Test
    void foretakForBrukerFinnesUtenAtForetakErSatt() {
        UUID funnet = jdbc.sql("SELECT company_id_for_user(?)").param(a.ownerUserId()).query(UUID.class).single();
        assertThat(funnet).isEqualTo(a.id());
    }

    @Test
    void bareEnkGodtas() throws SQLException {
        TestCompany c = createCompany("Blir AS");
        try (Connection owner = ownerConnection(); var st = owner.createStatement()) {
            assertThatThrownBy(() -> st.execute("UPDATE companies SET legal_form = 'AS' WHERE id = '" + c.id() + "'"))
                .hasMessageContaining("companies_legal_form_check");
        }
    }

    @Test
    void alleTabellerMedCompanyIdHarRls() {
        List<String> mangler = jdbc.sql("""
                SELECT c.relname
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'company_id' AND NOT a.attisdropped
                WHERE n.nspname = 'public' AND c.relkind = 'r' AND NOT c.relrowsecurity
                ORDER BY c.relname""")
            .query(String.class).list();
        assertThat(mangler).as("tabeller med company_id uten Row Level Security").containsExactlyElementsOf(UTEN_RLS);
        assertThat(jdbc.sql("SELECT relrowsecurity FROM pg_class WHERE relname = 'companies'").query(Boolean.class).single())
            .isTrue();
    }

    private <T> T asCompany(UUID companyId, java.util.function.Supplier<T> work) {
        return tx.execute(status -> {
            jdbc.sql("SELECT set_config('app.company_id', ?, true)").param(companyId.toString()).query().singleRow();
            return work.get();
        });
    }
}
