package no.aeregnskap.connections;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;
import no.aeregnskap.purchases.VoucherInbox;

/** Foretakets e-posttilkobling: lagre (etter vellykket innlogging), vise, koble fra og hente bilag. */
@Service
class MailConnections {

    static final String FEATURE = "epost";
    private static final int MAX_TRIES = 3;
    private static final Logger log = LoggerFactory.getLogger(MailConnections.class);
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    record View(boolean connected, String provider, String email, String username, String imapHost, Integer imapPort,
                String smtpHost, Integer smtpPort, boolean fetchEnabled, String fetchMode, boolean sendEnabled,
                OffsetDateTime lastCheckedAt, String lastResult, Boolean lastOk, Integer version) {
        static final View NONE = new View(false, null, null, null, null, null, null, null, true, "KNOWN_SUPPLIERS", false,
            null, null, null, null);
    }

    /** {@code password} tom ved endring betyr: behold det lagrede */
    record Request(String provider, String email, String username, String password, String imapHost, Integer imapPort,
                   String smtpHost, Integer smtpPort, Boolean tls, Boolean fetchEnabled, String fetchMode,
                   Boolean sendEnabled, Integer version) {
    }

    record FetchSummary(int messages, int vouchers, String result) {
    }

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final SecretCipher cipher;
    private final MailClient client;
    private final VoucherInbox inbox;
    private final AuditLog audit;
    private final FeatureService features;
    private final boolean allowPrivateHosts;

    MailConnections(CompanyContext context, JdbcClient jdbc, TransactionTemplate transaction, SecretCipher cipher,
                    MailClient client, VoucherInbox inbox, AuditLog audit, FeatureService features,
                    @Value("${regnskap.connections.allow-private-hosts:false}") boolean allowPrivateHosts) {
        this.context = context;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.cipher = cipher;
        this.client = client;
        this.inbox = inbox;
        this.audit = audit;
        this.features = features;
        this.allowPrivateHosts = allowPrivateHosts;
    }

    View get() {
        return inCompany(company -> view());
    }

    /** Logger inn først. Bare en tilkobling som virker blir lagret. */
    View save(Request r) {
        MailServers.Provider provider;
        try {
            provider = MailServers.Provider.valueOf(String.valueOf(r.provider()).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiProblem.invalid("INVALID_PROVIDER", "Velg e-postleverandør.");
        }
        String email = r.email() == null ? "" : r.email().strip().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(email).matches() || email.length() > 254) {
            throw ApiProblem.invalid("INVALID_EMAIL", "E-postadressen ser ikke riktig ut.");
        }
        String username = r.username() == null || r.username().isBlank() ? email : r.username().strip();
        if (username.length() > 254) {
            throw ApiProblem.invalid("INVALID_USERNAME", "Brukernavnet er for langt.");
        }
        MailServers.Servers servers = provider == MailServers.Provider.OTHER
            ? MailServers.checkOther(r.imapHost(), r.imapPort(), r.smtpHost(), r.smtpPort(), allowPrivateHosts, r.tls())
            : MailServers.known(provider, email);
        String mode = r.fetchMode() == null ? "KNOWN_SUPPLIERS" : r.fetchMode().toUpperCase(Locale.ROOT);
        if (!mode.equals("ALL") && !mode.equals("KNOWN_SUPPLIERS")) {
            throw ApiProblem.invalid("INVALID_FETCH_MODE", "Velg hvilke fakturaer som skal hentes.");
        }
        boolean fetch = r.fetchEnabled() == null || r.fetchEnabled();
        boolean send = Boolean.TRUE.equals(r.sendEnabled());
        if (!fetch && !send) {
            throw ApiProblem.invalid("NOTHING_ENABLED", "Velg minst én ting tilkoblingen skal brukes til.");
        }
        // Passord: nytt, eller det lagrede når brukeren ikke har skrevet inn noe
        record Existing(UUID company, String password) { }
        Existing existing = inCompany(company -> new Existing(company, jdbc.sql(
                "SELECT password_enc FROM company_mail_connections WHERE company_id = current_company_id()")
            .query(byte[].class).optional().map(enc -> cipher.decrypt(enc, company)).orElse(null)));
        String password = r.password() == null || r.password().isEmpty() ? existing.password() : r.password();
        if (password == null || password.isEmpty() || password.length() > 500) {
            throw ApiProblem.invalid("INVALID_PASSWORD", "Skriv inn passordet (helst et app-passord).");
        }
        MailClient.Account account = new MailClient.Account(email, username, password, servers);
        try {
            client.verify(account, send);
        } catch (MailClient.MailProblem e) {
            throw ApiProblem.invalid(e.code, e.getMessage());
        }
        byte[] encrypted = cipher.encrypt(password, existing.company());
        return inCompany(company -> {
            int changed = jdbc.sql("""
                INSERT INTO company_mail_connections (company_id, provider, email, username, password_enc, imap_host, imap_port,
                    smtp_host, smtp_port, use_tls, fetch_enabled, fetch_mode, send_enabled)
                VALUES (current_company_id(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (company_id) DO UPDATE SET provider = EXCLUDED.provider, email = EXCLUDED.email,
                    username = EXCLUDED.username, password_enc = EXCLUDED.password_enc, imap_host = EXCLUDED.imap_host,
                    imap_port = EXCLUDED.imap_port, smtp_host = EXCLUDED.smtp_host, smtp_port = EXCLUDED.smtp_port,
                    use_tls = EXCLUDED.use_tls, fetch_enabled = EXCLUDED.fetch_enabled, fetch_mode = EXCLUDED.fetch_mode,
                    send_enabled = EXCLUDED.send_enabled,
                    -- Ny konto, eller fra «bare mine leverandører» til «alle»: se på de siste 30 dagene. Ingen hentes to ganger.
                    uid_validity = CASE WHEN company_mail_connections.email = EXCLUDED.email
                        AND company_mail_connections.imap_host = EXCLUDED.imap_host
                        AND (EXCLUDED.fetch_mode = 'KNOWN_SUPPLIERS' OR company_mail_connections.fetch_mode = 'ALL')
                        THEN company_mail_connections.uid_validity END,
                    last_uid = CASE WHEN company_mail_connections.email = EXCLUDED.email
                        AND company_mail_connections.imap_host = EXCLUDED.imap_host
                        AND (EXCLUDED.fetch_mode = 'KNOWN_SUPPLIERS' OR company_mail_connections.fetch_mode = 'ALL')
                        THEN company_mail_connections.last_uid END,
                    failed_uid = NULL, failed_count = 0, updated_at = now(), version = company_mail_connections.version + 1
                WHERE company_mail_connections.version = ?
                """).params(provider.name(), email, username, encrypted, servers.imapHost(), servers.imapPort(),
                    servers.smtpHost(), servers.smtpPort(), servers.tls(), fetch, mode, send,
                    r.version() == null ? -1 : r.version()).update();
            if (changed == 0) {
                throw ApiProblem.conflict("STALE_VERSION", "Tilkoblingen er endret et annet sted. Last siden på nytt.");
            }
            audit.record(AuditEvent.of("MAIL_CONNECTED").company(company).actor(actor())
                .detail("provider", provider.name()).detail("fetch", String.valueOf(fetch)).detail("send", String.valueOf(send)));
            return view();
        });
    }

    View remove() {
        return inCompany(company -> {
            int removed = jdbc.sql("DELETE FROM company_mail_connections WHERE company_id = current_company_id()").update();
            if (removed > 0) {
                audit.record(AuditEvent.of("MAIL_DISCONNECTED").company(company).actor(actor()));
            }
            return view();
        });
    }

    /** «Hent nå» fra innstillingene */
    FetchSummary fetchNow() {
        UUID company = inCompany(c -> {
            if (jdbc.sql("SELECT fetch_enabled FROM company_mail_connections WHERE company_id = current_company_id()")
                    .query(Boolean.class).optional().orElse(false)) {
                return c;
            }
            throw ApiProblem.conflict("MAIL_FETCH_OFF", "Koble til e-post og slå på henting av fakturaer først.");
        });
        return fetch(company);
    }

    /** Om funksjonen er på for foretaket. For jobben, som ikke har noen innlogget bruker. */
    boolean enabledFor(UUID company) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            context.enterForJob(company);
            return features.enabled(FEATURE);
        }));
    }

    /**
     * Henter nye fakturaer for ett foretak. Brukes av jobben og «Hent nå». Nettverk skjer utenfor transaksjoner;
     * hver e-post lagres i sin egen korte transaksjon.
     */
    FetchSummary fetch(UUID company) {
        record Loaded(MailClient.Account account, Long validity, Long lastUid, boolean all, Long failedUid, int failedCount,
                      int version, VoucherInbox.Intake intake) { }
        Loaded loaded = transaction.execute(status -> {
            context.enterForJob(company);
            return jdbc.sql("SELECT * FROM company_mail_connections WHERE company_id = current_company_id() AND fetch_enabled")
                .query((rs, n) -> new Loaded(new MailClient.Account(rs.getString("email"), rs.getString("username"),
                        cipher.decrypt(rs.getBytes("password_enc"), company),
                        new MailServers.Servers(rs.getString("imap_host"), rs.getInt("imap_port"), rs.getString("smtp_host"),
                            rs.getInt("smtp_port"), rs.getBoolean("use_tls"))),
                    (Long) rs.getObject("uid_validity"), (Long) rs.getObject("last_uid"),
                    "ALL".equals(rs.getString("fetch_mode")), (Long) rs.getObject("failed_uid"), rs.getInt("failed_count"), rs.getInt("version"), null))
                .optional()
                .map(l -> new Loaded(l.account(), l.validity(), l.lastUid(), l.all(), l.failedUid(), l.failedCount(),
                    l.version(), inbox.open()))
                .orElse(null);
        });
        if (loaded == null) {
            return new FetchSummary(0, 0, "Ikke koblet til");
        }
        var counts = new Counts();
        String result;
        boolean ok;
        MailClient.FetchResult fetched = null;
        try {
            fetched = client.fetch(loaded.account(), loaded.validity(), loaded.lastUid(),
                incoming -> receive(company, loaded.intake(), loaded.all(), incoming, counts));
            if (fetched.problem() != null) {
                throw fetched.problem();
            }
            result = counts.text(fetched);
            ok = true;
        } catch (MailClient.MailProblem e) {
            result = e.getMessage();
            ok = false;
            log.info("E-posthenting feilet: kode={}", e.code);
        }
        if (fetched != null && fetched.failedUid() != null && fetched.failedUid().equals(loaded.failedUid()) && loaded.failedCount() + 1 >= MAX_TRIES) {
            // Samme e-post har brutt forbindelsen hver gang. Gå videre, ellers kommer ingen nye fakturaer inn.
            fetched = new MailClient.FetchResult(fetched.uidValidity(), fetched.failedUid(), fetched.unreadable() + 1, true, null, null);
            result = counts.text(fetched);
            ok = true;
            log.warn("En e-post ble hoppet over etter {} forsøk", MAX_TRIES);
        }
        MailClient.FetchResult done = fetched;
        String finalResult = result;
        boolean finalOk = ok;
        transaction.executeWithoutResult(status -> {
            context.enterForJob(company);
            Long failed = done == null ? loaded.failedUid() : done.failedUid();
            int count = done == null ? loaded.failedCount() : failed == null ? 0 : failed.equals(loaded.failedUid()) ? loaded.failedCount() + 1 : 1;
            // Byttet brukeren konto imens, gjelder ikke plasseringen lenger
            jdbc.sql("""
                UPDATE company_mail_connections SET last_checked_at = now(), last_result = ?, last_ok = ?,
                    uid_validity = coalesce(?, uid_validity), last_uid = coalesce(?, last_uid), failed_uid = ?, failed_count = ?
                WHERE company_id = current_company_id() AND version = ?""")
                .params(finalResult.length() > 300 ? finalResult.substring(0, 300) : finalResult, finalOk,
                    done == null ? null : done.uidValidity(), done == null ? null : done.lastUid(), failed, count, loaded.version())
                .update();
        });
        return new FetchSummary(counts.messages, counts.review, result);
    }

    /**
     * Leser vedleggene i én e-post og lagrer dem. Med «bare mine leverandører» lagres et vedlegg fra en ukjent avsender
     * bare når innholdet viser en av leverandørene. Resten blir aldri lagret.
     */
    private MailClient.Next receive(UUID company, VoucherInbox.Intake intake, boolean all, MailClient.Incoming incoming, Counts counts) {
        boolean trusted = all || intake.knowsSender(incoming.from());
        if ((!trusted && !intake.canRecognize()) || imported(company, incoming.key())) {
            return MailClient.Next.CONTINUE;
        }
        var wanted = new ArrayList<VoucherInbox.Read>();
        for (MailClient.Attachment a : incoming.attachments()) {
            var read = inbox.read(intake, a.filename(), a.content(), incoming.from());
            if (read.busy()) {
                return MailClient.Next.STOP; // e-posten tas på nytt neste gang
            }
            if (trusted || read.knownSupplier()) {
                wanted.add(read);
            }
        }
        if (wanted.isEmpty()) {
            return MailClient.Next.CONTINUE;
        }
        record Stored(int review, int other) { }
        Stored stored;
        try {
            stored = transaction.execute(status -> {
                context.enterForJob(company);
                int inserted = jdbc.sql("""
                    INSERT INTO mail_imported_messages (company_id, message_key) VALUES (current_company_id(), ?)
                    ON CONFLICT DO NOTHING""").param(incoming.key()).update();
                if (inserted == 0) {
                    return new Stored(0, 0); // hentet av en annen kjøring imens
                }
                int review = 0;
                int other = 0;
                for (var read : wanted) {
                    try {
                        if (inbox.receiveFromEmail(read, incoming.from())) {
                            review++;
                        } else {
                            other++;
                        }
                    } catch (ApiProblem skipped) {
                        // feil filtype eller for stor: hoppes over
                    }
                }
                audit.record(AuditEvent.of("MAIL_MESSAGE_IMPORTED").company(company).detail("vouchers", String.valueOf(review))
                    .detail("other", String.valueOf(other)));
                return new Stored(review, other);
            });
        } catch (DataIntegrityViolationException e) {
            // Innhold databasen ikke tar imot. E-posten hoppes over, ellers ville den stoppet alle senere.
            log.warn("En e-post kunne ikke lagres: feiltype={}", e.getClass().getSimpleName());
            return MailClient.Next.UNREADABLE;
        }
        counts.messages++;
        counts.review += stored.review();
        counts.other += stored.other();
        return MailClient.Next.CONTINUE;
    }

    private boolean imported(UUID company, String key) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            context.enterForJob(company);
            return jdbc.sql("SELECT EXISTS (SELECT 1 FROM mail_imported_messages WHERE message_key = ?)").param(key).query(Boolean.class).single();
        }));
    }

    private static final class Counts {
        private int messages;
        private int review;
        private int other;

        String text(MailClient.FetchResult fetched) {
            var text = new StringBuilder(review == 0 ? "Ingen nye fakturaer" : "Hentet " + review + " bilag til gjennomgang");
            if (other > 0) {
                text.append(". ").append(other).append(" vedlegg lagt i «Andre vedlegg»");
            }
            if (fetched.unreadable() > 0) {
                text.append(". ").append(fetched.unreadable() == 1 ? "1 e-post" : fetched.unreadable() + " e-poster")
                    .append(" kunne ikke leses. Sjekk innboksen selv");
            }
            if (fetched.more()) {
                text.append(". Flere e-poster hentes neste gang");
            }
            return text.toString();
        }
    }

    /** Konto for sending fra innlogget foretak (kalles med foretaket satt) */
    Optional<MailClient.Account> sendingAccount() {
        UUID company = jdbc.sql("SELECT current_company_id()").query(UUID.class).optional().orElse(null);
        if (company == null || !features.enabled(FEATURE)) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT * FROM company_mail_connections WHERE company_id = current_company_id() AND send_enabled")
            .query((rs, n) -> new MailClient.Account(rs.getString("email"), rs.getString("username"),
                cipher.decrypt(rs.getBytes("password_enc"), company),
                new MailServers.Servers(rs.getString("imap_host"), rs.getInt("imap_port"), rs.getString("smtp_host"),
                    rs.getInt("smtp_port"), rs.getBoolean("use_tls")))).optional();
    }

    private View view() {
        return jdbc.sql("SELECT * FROM company_mail_connections WHERE company_id = current_company_id()")
            .query((rs, n) -> new View(true, rs.getString("provider"), rs.getString("email"), rs.getString("username"),
                rs.getString("imap_host"), rs.getInt("imap_port"), rs.getString("smtp_host"), rs.getInt("smtp_port"),
                rs.getBoolean("fetch_enabled"), rs.getString("fetch_mode"), rs.getBoolean("send_enabled"),
                rs.getObject("last_checked_at", OffsetDateTime.class), rs.getString("last_result"),
                (Boolean) rs.getObject("last_ok"), rs.getInt("version")))
            .optional().orElse(View.NONE);
    }

    private <T> T inCompany(java.util.function.Function<UUID, T> work) {
        return context.withApprovedCompany(company -> {
            if (!features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(company);
        });
    }

    private static UUID actor() {
        return CurrentUsers.current().map(u -> u.id()).orElse(null);
    }
}
