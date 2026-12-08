package no.aeregnskap.ehf;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <b>Demo-verdi:</b> later som den sender via Recommand. Svarer «levert» og gir samme referanse for samme
 * forsendelse. Sender ingenting ut. Byttes med en ekte {@code RecommandTransport} når kontoen finnes
 * (se {@code docs/demo-verdier.md}).
 */
class DemoRecommandTransport implements EInvoiceTransport {

    private static final Logger log = LoggerFactory.getLogger(DemoRecommandTransport.class);

    private final Set<String> unknownRecipients;
    private final Map<java.util.UUID, String> sent = new ConcurrentHashMap<>();

    /** @param unknownRecipients Peppol-ID-er som skal late som de ikke finnes (for testing) */
    DemoRecommandTransport(Set<String> unknownRecipients) {
        this.unknownRecipients = Set.copyOf(unknownRecipients);
    }

    @Override
    public String displayName() {
        return "Recommand (demo – sender ingenting)";
    }

    @Override
    public boolean recipientExists(String participantId) {
        return !unknownRecipients.contains(participantId);
    }

    @Override
    public Receipt send(Document document) throws Exception {
        String reference = sent.computeIfAbsent(document.idempotencyKey(), key -> "demo-" + sha256(key.toString()).substring(0, 16));
        // Bare id-er i loggen, aldri innholdet
        log.info("Demo-EHF: {} til {} lagret lokalt (referanse {})", document.documentType(), document.recipientId(), reference);
        return new Receipt(reference, true);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
