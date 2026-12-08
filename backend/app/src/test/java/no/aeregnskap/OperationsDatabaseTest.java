package no.aeregnskap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

class OperationsDatabaseTest extends PostgresIntegrationTest {

    @Test
    void driftHarBareGodkjenningsmetadataOgIngenTilgangTilRegnskapEllerInnlogging() throws SQLException {
        createCompany("Foretak for drift");
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "regnskap_operations", OPERATIONS_PASSWORD);
             var statement = connection.createStatement()) {
            try (var role = statement.executeQuery("SELECT rolbypassrls FROM pg_roles WHERE rolname = current_user")) {
                assertThat(role.next()).isTrue();
                assertThat(role.getBoolean(1)).isFalse();
            }
            try (var rows = statement.executeQuery("SELECT org_number, approval_status FROM companies")) {
                assertThat(rows.next()).isTrue();
            }
            for (String sql : new String[]{
                    "SELECT register_data FROM companies", "SELECT password_hash FROM users",
                    "SELECT * FROM audit_log", "SELECT * FROM outbox", "SELECT * FROM spring_session",
                    "UPDATE companies SET name = 'Endret'", "SET ROLE regnskap_app"}) {
                assertThatThrownBy(() -> statement.execute(sql))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
            }
        }
    }
}
