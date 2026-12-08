package no.aeregnskap.platform.mail;

/** Sender e-post. Feil logges, men stopper ikke det brukeren holder på med. */
public interface Mailer {

    void send(String to, String subject, String text);

    /** Som {@link #send}, men kaster unntak når e-posten ikke kan sendes. For varsler sikkerheten avhenger av. */
    void sendRequired(String to, String subject, String text) throws Exception;

    /**
     * Sender e-post med vedlegg (f.eks. faktura som PDF). Kaster unntak ved feil, så den som kaller
     * (outbox-jobben) kan prøve igjen.
     */
    void sendWithAttachment(String to, String subject, String text, Attachment attachment) throws Exception;

    record Attachment(String filename, String contentType, byte[] content) {
    }
}
