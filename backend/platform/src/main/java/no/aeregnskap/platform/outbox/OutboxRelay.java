package no.aeregnskap.platform.outbox;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.platform.ScheduledJobs;
import no.aeregnskap.platform.observability.ErrorEvents;

/**
 * Planlagt jobb som leverer hendelser fra outboxen. Hver hendelse behandles i sin egen transaksjon
 * med {@code FOR UPDATE SKIP LOCKED}, så flere instanser aldri tar samme hendelse samtidig.
 * Feil gir nytt forsøk med økende ventetid (maks 1 time).
 */
@Component
class OutboxRelay {

    static final int BATCH_SIZE = 20;
    static final String JOB = "outbox";
    private final ScheduledJobs jobs;
    private final ErrorEvents errors;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate savepoint;
    private final Map<String, OutboxHandler> handlers;

    OutboxRelay(JdbcClient jdbc, PlatformTransactionManager txManager, List<OutboxHandler> handlers, ErrorEvents errors,
                ScheduledJobs jobs, @Value("${regnskap.outbox.poll-interval:5s}") Duration interval) {
        this.jobs = jobs;
        this.errors = errors;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        // Mottakeren kjøres bak et savepoint: feiler den i databasen, rulles bare dens arbeid tilbake,
        // og vi kan fortsatt registrere feilen på hendelsen.
        this.savepoint = new TransactionTemplate(txManager);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.handlers = handlers.stream().collect(Collectors.toMap(OutboxHandler::eventType, Function.identity()));
        jobs.register(JOB, "Send utboks (EHF og e-post)", "hvert " + interval.toSeconds() + ". sekund", interval, this::deliver);
    }

    @Scheduled(fixedDelayString = "${regnskap.outbox.poll-interval:5s}")
    void poll() {
        jobs.run(JOB);
    }

    /** Én runde: opptil {@value #BATCH_SIZE} hendelser. Returnerer et kort resultat til driftssiden. */
    private String deliver() {
        int count = 0;
        for (int i = 0; i < BATCH_SIZE; i++) {
            Boolean processed;
            try {
                processed = tx.execute(status -> processNext());
            } catch (RuntimeException error) {
                errors.record(ErrorEvents.Source.OUTBOX, error);
                throw error;
            }
            if (!Boolean.TRUE.equals(processed)) {
                break;
            }
            count++;
        }
        return count == 0 ? "Ingenting å sende" : count + " behandlet";
    }

    /** Behandler neste ledige hendelse. Returnerer {@code false} når det ikke er flere. */
    boolean processNext() {
        Optional<OutboxMessage> next = jdbc.sql("""
                SELECT id, event_type, aggregate_id, company_id, payload::text AS payload, attempts
                FROM outbox
                WHERE processed_at IS NULL AND available_at <= now()
                ORDER BY id
                LIMIT 1
                FOR UPDATE SKIP LOCKED""")
            .query((rs, n) -> new OutboxMessage(
                rs.getLong("id"),
                rs.getString("event_type"),
                rs.getString("aggregate_id"),
                rs.getObject("company_id", UUID.class),
                rs.getString("payload"),
                rs.getInt("attempts")))
            .optional();
        if (next.isEmpty()) {
            return false;
        }
        OutboxMessage message = next.get();
        try {
            OutboxHandler handler = handlers.get(message.eventType());
            if (handler == null) {
                throw new IllegalStateException("Ingen mottaker for hendelsestypen " + message.eventType());
            }
            savepoint.executeWithoutResult(status -> {
                try {
                    handler.handle(message);
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new HandlerFailedException(e);
                }
            });
            jdbc.sql("UPDATE outbox SET processed_at = now(), attempts = attempts + 1, last_error = NULL WHERE id = ?")
                .param(message.id())
                .update();
        } catch (RuntimeException e) {
            Throwable cause = e instanceof HandlerFailedException ? e.getCause() : e;
            Duration wait = backoff(message.attempts() + 1);
            String reference = errors.record(ErrorEvents.Source.OUTBOX, cause);
            jdbc.sql("""
                    UPDATE outbox
                    SET attempts = attempts + 1, last_error = ?, available_at = now() + ?::interval
                    WHERE id = ?""")
                .params(reference, wait.toSeconds() + " seconds", message.id())
                .update();
        }
        return true;
    }

    /** 30 s, 1 min, 2 min, 4 min … maks 1 time. */
    static Duration backoff(int attempt) {
        long seconds = 30L << Math.min(attempt - 1, 7);
        return Duration.ofSeconds(Math.min(seconds, 3600));
    }

    private static final class HandlerFailedException extends RuntimeException {
        HandlerFailedException(Exception cause) {
            super(cause);
        }
    }

}
