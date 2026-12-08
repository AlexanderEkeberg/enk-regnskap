package no.aeregnskap.purchases;

import java.time.Duration;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.platform.ScheduledJobs;

/** Sletter vedlegg som har ligget i «Andre vedlegg» i 30 dager. Databasen avgjør hva som kan slettes, aldri bokførte bilag. */
@Component
class OtherAttachmentsJob {

    static final String JOB = "other-attachments";

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final CompanyContext context;
    private final AuditLog audit;
    private final ScheduledJobs jobs;

    OtherAttachmentsJob(JdbcClient jdbc, TransactionTemplate transaction, CompanyContext context, AuditLog audit, ScheduledJobs jobs) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.context = context;
        this.audit = audit;
        this.jobs = jobs;
        jobs.register(JOB, "Slett gamle «Andre vedlegg»", "hver 6. time", Duration.ofHours(6), this::purge);
    }

    @Scheduled(fixedDelay = 6 * 60 * 60 * 1000L, initialDelay = 5 * 60 * 1000L)
    void scheduled() {
        jobs.run(JOB);
    }

    private String purge() {
        record Deleted(UUID company, long count) { }
        return transaction.execute(status -> {
            var deleted = jdbc.sql("SELECT company, deleted FROM purge_other_attachments()")
                .query((rs, n) -> new Deleted(rs.getObject("company", UUID.class), rs.getLong("deleted"))).list();
            for (var d : deleted) {
                context.enterForJob(d.company());
                audit.record(AuditEvent.of("OTHER_ATTACHMENTS_DELETED").company(d.company()).detail("count", String.valueOf(d.count())));
            }
            return deleted.stream().mapToLong(Deleted::count).sum() + " slettet";
        });
    }
}
