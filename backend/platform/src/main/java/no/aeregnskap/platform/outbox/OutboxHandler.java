package no.aeregnskap.platform.outbox;

/**
 * Leverer én type hendelse. Kastes et unntak, prøves hendelsen igjen senere med økende ventetid.
 * Må tåle å få samme hendelse mer enn én gang.
 */
public interface OutboxHandler {

    String eventType();

    void handle(OutboxMessage message) throws Exception;
}
