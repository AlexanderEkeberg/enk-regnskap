package no.aeregnskap;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Felles oppsett for integrasjonstester: én ekte PostgreSQL i Docker for alle testklassene.
 *
 * <p>Som i drift kjører Flyway som eieren av tabellene (containerens superbruker), mens appen
 * kobler til som den begrensede brukeren {@code regnskap_app}. Planlagte jobber er slått av,
 * så testene styrer selv når outboxen behandles.
 */
@SpringBootTest(properties = {
    "regnskap.scheduling.enabled=false",
    "regnskap.security.breached-password-check=off"
})
@org.springframework.context.annotation.Import(TestBeans.class)
@AutoConfigureMockMvc
public abstract class PostgresIntegrationTest {

    static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine").withDatabaseName("regnskap");

    static final String OPERATIONS_PASSWORD = "testpassord-for-regnskap-drift";
    static final String APP_PASSWORD = "testpassord-for-regnskap-app";

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        // E-posttester bruker en lokal testserver uten TLS
        registry.add("regnskap.connections.allow-private-hosts", () -> "true");
        registry.add("regnskap.ehf.recommand.base-url", FakeRecommand::baseUrl);
        registry.add("regnskap.public-url", () -> "https://regnskap.test");
        registry.add("regnskap.operations.database-password", () -> OPERATIONS_PASSWORD);
        registry.add("spring.flyway.user", POSTGRES::getUsername);
        registry.add("spring.flyway.password", POSTGRES::getPassword);
    }

    /** Tilkobling som eieren av tabellene (omgår RLS), for å lage testdata og prøve eierens grenser. */
    protected static Connection ownerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** Tilkobling som driftens databasebruker. */
    protected static Connection operationsConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "regnskap_operations", OPERATIONS_PASSWORD);
    }

    /** Tilkobling som appens databasebruker, utenom Springs transaksjoner. */
    protected static Connection appConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "regnskap_app", APP_PASSWORD);
    }

    /** Lager en bruker og et godkjent ENK direkte i databasen (som eier). Returnerer foretakets id. */
    protected static TestCompany createCompany(String name) throws SQLException {
        UUID userId = UUID.randomUUID();
        UUID companyId = UUID.randomUUID();
        String orgNumber = String.valueOf(ThreadLocalRandom.current().nextLong(100_000_000L, 1_000_000_000L));
        try (Connection c = ownerConnection()) {
            try (var ps = c.prepareStatement("INSERT INTO users (id, email, full_name) VALUES (?, ?, ?)")) {
                ps.setObject(1, userId);
                ps.setString(2, userId + "@test.no");
                ps.setString(3, name);
                ps.executeUpdate();
            }
            try (var ps = c.prepareStatement("""
                    INSERT INTO companies (id, owner_user_id, org_number, name, legal_form, approval_status)
                    VALUES (?, ?, ?, ?, 'ENK', 'APPROVED')""")) {
                ps.setObject(1, companyId);
                ps.setObject(2, userId);
                ps.setString(3, orgNumber);
                ps.setString(4, name);
                ps.executeUpdate();
            }
        }
        return new TestCompany(companyId, userId);
    }

    protected record TestCompany(UUID id, UUID ownerUserId) {
    }
}
