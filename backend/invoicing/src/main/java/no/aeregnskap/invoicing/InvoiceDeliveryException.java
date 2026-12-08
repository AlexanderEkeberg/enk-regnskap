package no.aeregnskap.invoicing;

/**
 * Sendingen gikk ikke. Meldingen vises for brukeren og skal ikke inneholde tekniske detaljer eller beløp.
 *
 * @see #permanent(String) feil som ikke går over av seg selv (ingen nye automatiske forsøk)
 * @see #manual(String) fakturaen må sendes manuelt (status «Send selv»)
 */
public class InvoiceDeliveryException extends Exception {

    enum Kind { RETRY, PERMANENT, MANUAL }

    private final Kind kind;

    private InvoiceDeliveryException(Kind kind, String userMessage, Throwable cause) {
        super(userMessage, cause);
        this.kind = kind;
    }

    /** Midlertidig feil. Prøves igjen automatisk. */
    public static InvoiceDeliveryException retry(String userMessage, Throwable cause) {
        return new InvoiceDeliveryException(Kind.RETRY, userMessage, cause);
    }

    public static InvoiceDeliveryException permanent(String userMessage) {
        return new InvoiceDeliveryException(Kind.PERMANENT, userMessage, null);
    }

    public static InvoiceDeliveryException manual(String userMessage) {
        return new InvoiceDeliveryException(Kind.MANUAL, userMessage, null);
    }

    Kind kind() {
        return kind;
    }
}
