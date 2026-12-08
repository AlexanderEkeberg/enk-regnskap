package no.aeregnskap.connections;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import no.aeregnskap.platform.ScheduledJobs;

/** Henter fakturaer fra tilkoblede e-postkontoer hvert 15. minutt, ett foretak om gangen. */
@Component
class MailFetchJob {

    static final String JOB = "mail-fetch";
    private static final Logger log = LoggerFactory.getLogger(MailFetchJob.class);

    private final JdbcClient jdbc;
    private final MailConnections connections;
    private final ScheduledJobs jobs;

    MailFetchJob(JdbcClient jdbc, MailConnections connections, ScheduledJobs jobs) {
        this.jdbc = jdbc;
        this.connections = connections;
        this.jobs = jobs;
        jobs.register(JOB, "Hent fakturaer fra e-post", "hvert 15. minutt", Duration.ofMinutes(15), this::runAll);
    }

    @Scheduled(fixedDelayString = "${regnskap.connections.fetch-interval:15m}", initialDelayString = "2m")
    void scheduled() {
        jobs.run(JOB);
    }

    String runAll() {
        // Bryteren gjelder per foretak, så den må sjekkes med foretaket satt
        List<UUID> due = jdbc.sql("SELECT * FROM mail_fetch_due()").query(UUID.class).list().stream()
            .filter(connections::enabledFor).toList();
        int vouchers = 0;
        int failed = 0;
        for (UUID company : due) {
            try {
                vouchers += connections.fetch(company).vouchers();
            } catch (RuntimeException e) {
                failed++;
                log.warn("E-posthenting for et foretak feilet: feiltype={}", e.getClass().getSimpleName());
            }
        }
        return due.size() + " kontoer, " + vouchers + " nye bilag" + (failed > 0 ? ", " + failed + " feilet" : "");
    }
}
