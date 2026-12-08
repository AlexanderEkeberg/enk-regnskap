package no.aeregnskap.platform.outbox;

import java.util.UUID;

/** En hendelse fra outboxen slik mottakeren ser den. */
public record OutboxMessage(long id, String eventType, String aggregateId, UUID companyId, String payloadJson,
                            int attempts) {
}
