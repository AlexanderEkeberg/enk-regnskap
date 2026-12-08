package no.aeregnskap.platform.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Setter passord og LOGIN for appens databasebruker ({@code regnskap_app}) etter hver migrering.
 *
 * <p>Migreringene kjøres av eieren av tabellene. Appen selv kobler til som {@code regnskap_app},
 * som ikke eier noe og ikke kan omgå Row Level Security. Passordet kommer fra miljøvariabelen
 * {@code DB_APP_PASSWORD} og står aldri i en migreringsfil eller i Flyway-historikken.
 * Bytter du passordet i miljøet, oppdateres det ved neste oppstart.
 */
@Component
class AppDatabaseUserCallback implements Callback {

    static final String APP_ROLE = "regnskap_app";

    private final String username;
    private final String password;
    private final String operationsPassword;

    AppDatabaseUserCallback(
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password:}") String password,
            @Value("${regnskap.operations.database-password:}") String operationsPassword) {
        this.username = username;
        this.password = password;
        this.operationsPassword = operationsPassword;
    }

    @Override
    public boolean supports(Event event, Context context) {
        return event == Event.AFTER_MIGRATE;
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
        return true;
    }

    @Override
    public void handle(Event event, Context context) {
        if (!APP_ROLE.equals(username)) {
            throw new IllegalStateException(
                "spring.datasource.username må være '" + APP_ROLE + "' (rollen migreringene gir rettigheter til), var '"
                    + username + "'");
        }
        if (password == null || password.length() < 16) {
            throw new IllegalStateException(
                "DB_APP_PASSWORD mangler eller er kortere enn 16 tegn. Sett det i infra/.env.");
        }
        if (!operationsPassword.isEmpty() && (operationsPassword.length() < 16 || operationsPassword.equals(password))) {
            throw new IllegalStateException("DB_OPERATIONS_PASSWORD må være separat og ha minst 16 tegn.");
        }
        Connection connection = context.getConnection();
        try {
            configureRole(connection, APP_ROLE, password);
            configureRole(connection, "regnskap_operations", operationsPassword);
        } catch (SQLException e) {
            throw new IllegalStateException("Kunne ikke sette passord for " + APP_ROLE, e);
        }
    }

    private void configureRole(Connection connection, String role, String secret) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT set_config('regnskap.login_role', ?, false), set_config('regnskap.login_password', ?, false)")) {
            ps.setString(1, role);
            ps.setString(2, secret);
            ps.execute();
        }
        try (Statement st = connection.createStatement()) {
            st.execute("""
                DO $$
                DECLARE
                    role_name text := current_setting('regnskap.login_role');
                    role_password text := current_setting('regnskap.login_password');
                BEGIN
                    IF role_password = '' THEN
                        EXECUTE format('ALTER ROLE %I NOLOGIN PASSWORD NULL', role_name);
                    ELSE
                        EXECUTE format('ALTER ROLE %I LOGIN PASSWORD %L', role_name, role_password);
                    END IF;
                END
                $$""");
            st.execute("RESET regnskap.login_role");
            st.execute("RESET regnskap.login_password");
        }
    }

    @Override
    public String getCallbackName() {
        return "app-database-user";
    }
}
