package no.aeregnskap.platform.outbox;

import java.util.UUID;

/**
 * Skriver en hendelse til outbox-tabellen. Må kalles inne i samme transaksjon som endringen
 * hendelsen gjelder, så enten lagres begge eller ingen.
 */
public interface Outbox {

    /**
     * @param eventType   hendelsestype, f.eks. {@code invoice.issued}
     * @param aggregateId id-en til det hendelsen gjelder
     * @param companyId   foretaket, eller {@code null} for systemhendelser
     * @param payloadJson JSON med id-er og nøkler, ikke foretaksdata (tabellen har ikke RLS)
     */
    void publish(String eventType, String aggregateId, UUID companyId, String payloadJson);

    /** Som {@link #publish}, men hendelsen behandles tidligst etter {@code delay} (nye forsøk). */
    void publishAfter(String eventType, String aggregateId, UUID companyId, String payloadJson, java.time.Duration delay);
}
