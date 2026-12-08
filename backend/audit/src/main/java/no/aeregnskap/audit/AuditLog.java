package no.aeregnskap.audit;

/** Skriver til revisjonssporet ({@code audit_log}). Kan bare legge til, aldri endre. */
public interface AuditLog {

    /** Skriver i gjeldende transaksjon: rulles endringen tilbake, forsvinner også hendelsen. */
    void record(AuditEvent event);

    /** Skriver i egen transaksjon, så hendelsen blir stående selv om resten feiler (f.eks. mislykket innlogging). */
    void recordNow(AuditEvent event);
}
