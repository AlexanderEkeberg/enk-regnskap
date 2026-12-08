package no.aeregnskap.connections;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Sending fra foretakets egen e-post, når foretaket har koblet den til for sending. */
@Component
public class CompanyMail {

    private final MailConnections connections;
    private final MailClient client;

    CompanyMail(MailConnections connections, MailClient client) {
        this.connections = connections;
        this.client = client;
    }

    /**
     * Sender fra foretakets adresse. Kalles med foretaket satt (RLS).
     *
     * @return {@code false} når foretaket ikke har koblet til e-post for sending (bruk da appens felles avsender)
     * @throws IllegalStateException når sendingen feiler (meldingen er trygg å vise brukeren)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean sendIfConnected(String to, String subject, String text, String filename, String contentType, byte[] content) {
        var account = connections.sendingAccount();
        if (account.isEmpty()) {
            return false;
        }
        try {
            client.send(account.get(), to, subject, text, new MailClient.Attachment(filename, content), contentType);
        } catch (MailClient.MailProblem e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        return true;
    }
}
