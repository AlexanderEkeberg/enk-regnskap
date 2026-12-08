package no.aeregnskap.connections;

import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** EHF via foretakets egen Recommand-konto. Kalles med foretaket satt (RLS). */
@Component
public class CompanyEhf {

    /** Kontoen slik den er lagret. Skal aldri logges eller sendes til klienten. */
    public record Account(RecommandClient.Credentials credentials, String recommandCompanyId, boolean playground) {
    }

    public enum ProblemKind { RETRY, PERMANENT, RECONNECT }

    /** Feil fra Recommand med melding som er trygg å vise brukeren */
    public static final class EhfProblem extends RuntimeException {
        private final ProblemKind kind;

        EhfProblem(ProblemKind kind, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }

        public ProblemKind kind() {
            return kind;
        }
    }

    public record Receipt(String reference, boolean delivered) {
    }

    private final EhfConnections connections;
    private final RecommandClient recommand;

    CompanyEhf(EhfConnections connections, RecommandClient recommand) {
        this.connections = connections;
        this.recommand = recommand;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Account> account() {
        return connections.account();
    }

    public boolean recipientExists(Account account, String peppolId) {
        try {
            return recommand.recipientExists(account.credentials(), peppolId);
        } catch (RecommandClient.Failure e) {
            throw problem(e);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Receipt send(Account account, String recipient, String xml) {
        try {
            var sent = recommand.sendXml(account.credentials(), account.recommandCompanyId(), recipient, xml);
            connections.recordUsage(sent.documentId(), account.playground());
            return new Receipt("recommand:" + sent.documentId(), "delivered".equals(sent.deliveryStatus()));
        } catch (RecommandClient.Failure e) {
            throw problem(e);
        }
    }

    /**
     * Spør Recommand om leveringsstatus for en sending og publiserer {@link EhfDeliveryUpdate} når den er kjent.
     * Kalles med foretaket satt.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refreshStatus(Account account, java.util.UUID company, String reference) {
        if (reference == null || !reference.startsWith("recommand:")) {
            return;
        }
        try {
            var status = recommand.documentStatus(account.credentials(), reference.substring("recommand:".length()));
            if (status.status() != null) {
                connections.publish(company, reference, status.status(), status.failure());
            }
        } catch (RecommandClient.Failure e) {
            throw problem(e);
        }
    }

    private static EhfProblem problem(RecommandClient.Failure e) {
        if (e.status == 401 || e.status == 403) {
            return new EhfProblem(ProblemKind.RECONNECT,
                "Recommand avviste nøkkelen. Koble til Recommand på nytt under Innstillinger → Tilkoblinger.", e);
        }
        if (e.status == 400 || "recipient_not_found".equals(e.category) || "document_not_supported".equals(e.category)
            || "recipient_rejected".equals(e.category) || "duplicate".equals(e.category)) {
            return new EhfProblem(ProblemKind.PERMANENT, "Recommand sendte ikke fakturaen: " + e.getMessage(), e);
        }
        return new EhfProblem(ProblemKind.RETRY, "EHF-sendingen feilet hos Recommand. Prøver igjen.", e);
    }
}
