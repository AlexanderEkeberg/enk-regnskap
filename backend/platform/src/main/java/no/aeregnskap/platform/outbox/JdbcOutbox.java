package no.aeregnskap.platform.outbox;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class JdbcOutbox implements Outbox {

    private final JdbcClient jdbc;

    JdbcOutbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(String eventType, String aggregateId, UUID companyId, String payloadJson) {
        jdbc.sql("""
                INSERT INTO outbox (event_type, aggregate_id, company_id, payload)
                VALUES (?, ?, ?, ?::jsonb)""")
            .params(eventType, aggregateId, companyId, payloadJson == null ? "{}" : payloadJson)
            .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publishAfter(String eventType, String aggregateId, UUID companyId, String payloadJson,
                             java.time.Duration delay) {
        jdbc.sql("""
                INSERT INTO outbox (event_type, aggregate_id, company_id, payload, available_at)
                VALUES (?, ?, ?, ?::jsonb, now() + ?::interval)""")
            .params(eventType, aggregateId, companyId, payloadJson == null ? "{}" : payloadJson,
                delay.toSeconds() + " seconds")
            .update();
    }
}
