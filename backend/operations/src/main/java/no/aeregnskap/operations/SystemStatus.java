package no.aeregnskap.operations;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import no.aeregnskap.platform.DemoValue;

/**
 * Status for appen, integrasjonene og backup, til driftssiden. Bare det appen selv kan vite trygt:
 * tall for hele serveren (disk, prosessor, oppdateringer) hører hjemme i overvåkingstjenesten.
 */
@Component
class SystemStatus {

    record Integration(String name, String detail, boolean demo) {
    }

    record Demo(String name, String whatToDo) {
    }

    record Server(String version, String environment, String java, String postgres, Instant startedAt, long heapUsedMb,
                  long heapMaxMb, long databaseMb, int migrations, Instant lastMigrationAt) {
    }

    /** @param configured {@code false} lokalt, der backup-skriptene ikke kjører */
    record Backup(boolean configured, Instant lastSuccess, Instant lastRestoreTest) {
    }

    private static final Set<String> LOCAL_MAIL = Set.of("localhost", "127.0.0.1", "mailpit");

    private final Map<String, DemoValue> demoValues;
    private final String mailHost;
    private final boolean monitoringConfigured;
    private final String backupMarker;
    private final String version;
    private final String environment;

    SystemStatus(List<DemoValue> demoValues, @Value("${spring.mail.host:localhost}") String mailHost,
                 @Value("${regnskap.monitoring.token:}") String monitoringToken,
                 @Value("${regnskap.monitoring.backup-marker:}") String backupMarker,
                 @Value("${regnskap.version:utvikling}") String version,
                 @Value("${regnskap.environment:local}") String environment) {
        this.demoValues = demoValues.stream().collect(Collectors.toMap(DemoValue::name, d -> d, (a, b) -> a));
        this.mailHost = mailHost;
        this.monitoringConfigured = !monitoringToken.isBlank();
        this.backupMarker = backupMarker.strip();
        this.version = version;
        this.environment = environment;
    }

    List<Integration> integrations(long ehfSentMonth, long emailSentToday) {
        return List.of(
            new Integration("Recommand (EHF)", ehfSentMonth + " EHF sendt denne måneden", demo("EHF_TRANSPORT")),
            new Integration("Enhetsregisteret", "Brukes ved registrering av foretak", demo("ENTITY_REGISTER")),
            new Integration("E-post (SMTP)", emailSentToday + " fakturaer sendt på e-post i dag", LOCAL_MAIL.contains(mailHost)),
            new Integration("Feilrapportering", "Feil med referansekode, uten persondata", demo("ERROR_REPORTER")),
            new Integration("Overvåking utenfra", "Sjekker helsesiden hvert minutt og varsler deg", !monitoringConfigured));
    }

    List<Demo> demoValues() {
        return demoValues.values().stream().filter(DemoValue::active)
            .map(d -> new Demo(d.name(), d.whatToDo())).sorted((a, b) -> a.name().compareTo(b.name())).toList();
    }

    Server server(JdbcClient db) {
        Runtime runtime = Runtime.getRuntime();
        long mb = 1024 * 1024;
        String postgres = db.sql("SHOW server_version").query(String.class).single();
        long databaseMb = db.sql("SELECT pg_database_size(current_database())").query(Long.class).single() / mb;
        var migrations = db.sql("SELECT count(*), max(installed_on) FROM flyway_schema_history WHERE success AND version IS NOT NULL")
            .query((rs, n) -> new Object[] {rs.getInt(1), rs.getTimestamp(2)}).single();
        var last = (java.sql.Timestamp) migrations[1];
        return new Server(version, environment, Runtime.version().feature() + "", postgres.split(" ")[0],
            Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()),
            (runtime.totalMemory() - runtime.freeMemory()) / mb, runtime.maxMemory() / mb, databaseMb,
            (Integer) migrations[0], last == null ? null : last.toInstant());
    }

    Backup backup() {
        if (backupMarker.isEmpty()) {
            return new Backup(false, null, null);
        }
        Path marker = Path.of(backupMarker);
        return new Backup(true, read(marker), read(marker.resolveSibling("last-restore-test")));
    }

    private boolean demo(String name) {
        var value = demoValues.get(name);
        return value != null && value.active();
    }

    /** Filene inneholder bare et tidspunkt (ISO 8601) skrevet av skriptene i infra/backup. */
    private static Instant read(Path file) {
        try {
            return Instant.parse(Files.readString(file).strip());
        } catch (IOException | DateTimeParseException e) {
            return null;
        }
    }
}
