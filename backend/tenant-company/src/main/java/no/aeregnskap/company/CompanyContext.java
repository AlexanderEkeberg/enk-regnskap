package no.aeregnskap.company;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.identity.CurrentUser;
import no.aeregnskap.identity.CurrentUsers;

/** Setter RLS-konteksten for det godkjente foretaket som tilhører innlogget bruker. */
@Component
public class CompanyContext {

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    CompanyContext(JdbcClient jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /** Kjører arbeid i samme transaksjon som den forespørselsspesifikke RLS-konteksten. */
    public <T> T withApprovedCompany(Function<UUID, T> work) {
        return withOwner((owner, companyId) -> {
            UUID id = companyId.orElseThrow(CompanyContext::unapproved);
            boolean approved = jdbc.sql("SELECT approval_status = 'APPROVED' FROM companies WHERE id = ?")
                .param(id).query(Boolean.class).optional().orElse(false);
            if (!approved) {
                throw unapproved();
            }
            return work.apply(id);
        });
    }

    /**
     * For planlagte jobber (f.eks. outbox) som ikke har innlogget bruker: setter RLS for et bestemt foretak
     * i transaksjonen som allerede kjører. Foretaks-id-en kommer fra serverens egne data, aldri fra klienten.
     */
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void enterForJob(UUID companyId) {
        setCompany(companyId);
    }

    <T> T withOwner(OwnerWork<T> work) {
        CurrentUser owner = requireOwner();
        return transaction.execute(status -> {
            Optional<UUID> id = jdbc.sql("SELECT company_id_for_user(?)").param(owner.id())
                .query(UUID.class).optional();
            id.ifPresent(this::setCompany);
            return work.apply(owner, id);
        });
    }

    static CurrentUser requireOwner() {
        return CurrentUsers.current().filter(user -> "USER".equals(user.role()))
            .orElseThrow(() -> new CompanyAccessException(HttpStatus.FORBIDDEN, "COMPANY_ACCESS_REQUIRED",
                "Logg inn med en foretakskonto."));
    }

    void setCompany(UUID companyId) {
        jdbc.sql("SELECT set_config('app.company_id', ?, true)").param(companyId.toString()).query().singleRow();
    }

    private static CompanyAccessException unapproved() {
        return new CompanyAccessException(HttpStatus.FORBIDDEN, "COMPANY_NOT_APPROVED",
            "Foretaket må være godkjent før du kan bruke regnskapet.");
    }

    interface OwnerWork<T> {
        T apply(CurrentUser owner, Optional<UUID> companyId);
    }
}
