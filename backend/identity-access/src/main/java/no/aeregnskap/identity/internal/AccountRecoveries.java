package no.aeregnskap.identity.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.ScheduledJobs;
import no.aeregnskap.platform.mail.Mailer;

/**
 * Gjenoppretting for den som har mistet passkey, kodeapp og gjenopprettingskoder (tabellen {@code account_recoveries}).
 *
 * <ol>
 *   <li>Brukeren ber om hjelp. Svaret er likt enten kontoen finnes eller ikke.</li>
 *   <li>Drift ringer et kjent nummer, bekrefter med egen passkey og leser opp en engangskode.</li>
 *   <li>24 timers ventetid. Eieren får e-post og kan stoppe.</li>
 *   <li>Lenken på e-post og engangskoden trengs sammen. Drift har aldri lenken, og e-posten har aldri koden.</li>
 *   <li>Ny innlogging tas i bruk i samme transaksjon som alt gammelt fjernes.</li>
 * </ol>
 */
@Component
class AccountRecoveries {

    static final Duration WAIT = Duration.ofHours(24);
    static final Duration LINK_VALIDITY = Duration.ofHours(24);
    static final Duration REQUEST_VALIDITY = Duration.ofDays(14);
    static final int MAX_ATTEMPTS = 5;
    static final int MAX_REQUESTS_PER_DAY = 3;
    static final String FEATURE = "gjenoppretting";
    static final String JOB = "gjenoppretting";

    private static final int CODE_LENGTH = 8;
    private static final DateTimeFormatter WHEN =
        DateTimeFormatter.ofPattern("EEEE d. MMMM 'kl.' HH.mm", Locale.of("nb", "NO")).withZone(ZoneId.of("Europe/Oslo"));

    /** Det drift får når personen er bekreftet. Koden finnes bare her, og vises én gang. */
    record Confirmed(String code, Instant readyAt) {
    }

    /** @param link sann for lenken til nytt oppsett, usann for statuslenken i den første e-posten */
    record State(String state, boolean link, Instant readyAt, Instant linkExpiresAt) {
    }

    private record Row(UUID id, UUID userId, String status, Instant readyAt, Instant linkExpiresAt, String codeHash,
                       int attempts, String linkTokenHash, String newPasswordHash) {
        boolean open() {
            return "WAITING".equals(status) || "READY".equals(status);
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final UserAccounts accounts;
    private final CodeHasher hasher;
    private final AuditLog audit;
    private final Mailer mailer;
    private final FeatureService features;
    private final ScheduledJobs jobs;
    private final Clock clock;
    private final String baseUrl;

    AccountRecoveries(JdbcClient jdbc, TransactionTemplate tx, UserAccounts accounts, CodeHasher hasher, AuditLog audit,
                      Mailer mailer, FeatureService features, ScheduledJobs jobs, Clock clock,
                      @Value("${regnskap.security.webauthn.origins}") List<String> origins) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.accounts = accounts;
        this.hasher = hasher;
        this.audit = audit;
        this.mailer = mailer;
        this.features = features;
        this.jobs = jobs;
        this.clock = clock;
        // Adressen kommer fra oppsettet, aldri fra Host-headeren i forespørselen
        this.baseUrl = origins.getFirst().strip();
        jobs.register(JOB, "Gjenoppretting av innlogging", "hvert minutt", Duration.ofMinutes(1), this::runJob);
    }

    /** Brukeren ber om hjelp. Kaster aldri noe som viser om kontoen finnes. */
    void request(String email, String ip) {
        requireEnabled();
        Instant now = now();
        tx.executeWithoutResult(status -> {
            Optional<UserAccount> user = accounts.findByEmail(email)
                .filter(u -> u.active() && u.emailVerified() && "USER".equals(u.role()));
            UUID created = null;
            if (user.isPresent()) {
                UUID userId = user.get().id();
                accounts.lockRow(userId);
                int recent = jdbc.sql("SELECT count(*) FROM account_recoveries WHERE user_id = ? AND requested_at > ?")
                    .params(userId, ts(now.minus(Duration.ofDays(1)))).query(Long.class).single().intValue();
                if (recent < MAX_REQUESTS_PER_DAY) {
                    created = jdbc.sql("""
                        INSERT INTO account_recoveries (user_id, requested_at) VALUES (?, ?)
                        ON CONFLICT (user_id) WHERE status IN ('REQUESTED', 'WAITING', 'READY') DO NOTHING
                        RETURNING id""").params(userId, ts(now)).query(UUID.class).optional().orElse(null);
                }
            }
            // Begge utfall skriver én hendelse, så svartiden er omtrent den samme
            if (created != null) {
                audit.record(AuditEvent.of("RECOVERY_REQUESTED").actor(user.get().id()).ip(ip).detail("recovery", created.toString()));
            } else {
                audit.record(AuditEvent.of("ACCOUNT_HELP_IGNORED").ip(ip));
            }
        });
    }

    /**
     * Drift har ringt og bekreftet personen. Kan ikke varselet til eieren sendes, starter ikke ventetiden:
     * uten e-posten har eieren ingen mulighet til å stoppe.
     */
    Confirmed confirm(UUID operator, UUID id, String ip) {
        requireEnabled();
        Instant now = now();
        String code = Crypto.randomCode(CODE_LENGTH);
        String token = token();
        Instant readyAt = now.plus(WAIT);
        return tx.execute(status -> {
            Row row = lock("id = ?", id).filter(r -> "REQUESTED".equals(r.status())).orElseThrow(AccountRecoveries::changed);
            UserAccount user = activeUser(row.userId());
            jdbc.sql("""
                UPDATE account_recoveries SET status = 'WAITING', confirmed_at = ?, confirmed_by = ?, ready_at = ?,
                    code_hash = ?, status_token_hash = ?, operator_notified_at = coalesce(operator_notified_at, ?)
                WHERE id = ?""")
                .params(ts(now), operator, ts(readyAt), codeHash(id, code), tokenHash(token), ts(now), id).update();
            audit.record(AuditEvent.of("RECOVERY_CONFIRMED").actor(operator).ip(ip).detail("recovery", id.toString()));
            sendRequired(user.email(), "Ventetiden har startet for ny innlogging", """
                Hei,

                Du har bedt om hjelp til å komme inn igjen, og driftsansvarlig har bekreftet det på telefon.

                Du kan lage ny innlogging fra %s. Da sender vi deg en lenke.
                Ta vare på engangskoden du fikk på telefon.

                VAR DET IKKE DEG? Stopp det nå. Da skjer det ingenting med kontoen din:
                %s

                Se status:
                %s

                Vi ber aldri om passord eller koder på e-post.
                """.formatted(WHEN.format(readyAt), url("stopp", token), url("status", token)));
            return new Confirmed(code.substring(0, 4) + "-" + code.substring(4), readyAt);
        });
    }

    /** Drift avviser en forespørsel eller stopper en som er i gang. */
    void stopByOperator(UUID operator, UUID id, String ip) {
        UserAccount notify = tx.execute(status -> {
            Row row = lock("id = ?", id).filter(r -> r.open() || "REQUESTED".equals(r.status()))
                .orElseThrow(AccountRecoveries::changed);
            boolean rejected = "REQUESTED".equals(row.status());
            stop(row, rejected ? "REJECTED" : "OPERATOR", operator, ip);
            return rejected ? null : accounts.findById(row.userId()).orElse(null);
        });
        if (notify != null) {
            mailer.send(notify.email(), "Gjenopprettingen er stoppet", """
                Hei,

                Driftsansvarlig har stoppet gjenopprettingen av innloggingen din. Lenken og engangskoden virker ikke.
                Innloggingen din er som før.

                Trenger du fortsatt hjelp, kan du be om det på nytt fra innloggingssiden.
                """);
        }
    }

    Optional<State> state(String token) {
        if (!validToken(token)) {
            return Optional.empty();
        }
        String hash = tokenHash(token);
        return jdbc.sql("SELECT * FROM account_recoveries WHERE status_token_hash = ? OR link_token_hash = ?")
            .params(hash, hash).query(AccountRecoveries::map).optional()
            .map(r -> new State(linkExpired(r) ? "EXPIRED" : r.status(), hash.equals(r.linkTokenHash()), r.readyAt(), r.linkExpiresAt()));
    }

    /** Eieren stopper med lenken fra en av e-postene. */
    void stopByUser(String token, String ip) {
        boolean stopped = Boolean.TRUE.equals(tx.execute(status -> {
            Row row = lockByToken(token).orElseThrow(AccountRecoveries::invalidLink);
            if ("STOPPED".equals(row.status())) {
                return false;
            }
            if (!row.open()) {
                throw changed();
            }
            stop(row, "USER", row.userId(), ip);
            return true;
        }));
        if (stopped) {
            notifyOperators("En gjenoppretting er stoppet",
                "Brukeren har stoppet en gjenoppretting av innlogging. Noen kan ha prøvd å ta over kontoen. Se Drift → Kontoer.");
        }
    }

    /** Lenken og engangskoden sammen. Returnerer brukeren som nå kan lage ny innlogging. */
    UserAccount redeem(String token, String code, String ip) {
        requireEnabled();
        record Outcome(UserAccount user, ApiException error, boolean stopped) {
        }
        // Feil returneres i stedet for å kastes, så tellingen av forsøk ikke rulles tilbake
        Outcome outcome = tx.execute(status -> {
            Row row = lockByToken(token)
                .filter(r -> "READY".equals(r.status()) && !linkExpired(r) && tokenHash(token).equals(r.linkTokenHash()))
                .orElse(null);
            if (row == null) {
                return new Outcome(null, invalidLink(), false);
            }
            String normalized = code == null ? "" : code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
            if (!Crypto.constantTimeEquals(row.codeHash(), codeHash(row.id(), normalized))) {
                int attempts = row.attempts() + 1;
                jdbc.sql("UPDATE account_recoveries SET attempts = ? WHERE id = ?").params(attempts, row.id()).update();
                audit.record(AuditEvent.of("RECOVERY_CODE_FAILED").actor(row.userId()).ip(ip).detail("recovery", row.id().toString()));
                if (attempts >= MAX_ATTEMPTS) {
                    stop(row, "ATTEMPTS", row.userId(), ip);
                    return new Outcome(null, new ApiException(HttpStatus.UNAUTHORIZED, "RECOVERY_STOPPED",
                        "For mange feil. Du må be om hjelp på nytt."), true);
                }
                int left = MAX_ATTEMPTS - attempts;
                return new Outcome(null, ApiException.unauthorized("INVALID_CODE",
                    "Koden stemmer ikke. Du har %d forsøk igjen. Etter det må du be om hjelp på nytt.".formatted(left)), false);
            }
            UserAccount user = accounts.findById(row.userId()).filter(UserAccount::active).orElse(null);
            if (user == null) {
                return new Outcome(null, invalidLink(), false);
            }
            audit.record(AuditEvent.of("RECOVERY_CODE_ACCEPTED").actor(user.id()).ip(ip).detail("recovery", row.id().toString()));
            return new Outcome(user, null, false);
        });
        if (outcome.stopped()) {
            notifyOperators("En gjenoppretting er stoppet",
                "Engangskoden ble skrevet feil for mange ganger, så gjenopprettingen er stoppet. Se Drift → Kontoer.");
        }
        if (outcome.error() != null) {
            throw outcome.error();
        }
        return outcome.user();
    }

    /** Det nye passordet legges til side, og tas først i bruk når resten av oppsettet er ferdig. */
    void savePassword(UUID userId, String hash) {
        tx.executeWithoutResult(status -> {
            Row row = lockForSetup(userId);
            jdbc.sql("UPDATE account_recoveries SET new_password_hash = ? WHERE id = ?").params(hash, row.id()).update();
        });
    }

    /**
     * Bytter all innlogging i én transaksjon: gamle passkeys, kodeapp, koder, enheter og økter fjernes, og det nye tas i bruk.
     * Er gjenopprettingen stoppet eller utløpt i mellomtiden, skjer ingenting. En ny passkey kan dermed aldri bli
     * liggende på en konto der eieren har trykket stopp.
     *
     * @param sessionId økten som gjør oppsettet, den eneste som beholdes
     * @param activate  lagrer den nye passkeyen eller kodeappen. Kalles etter at gamle passkeys er slettet.
     */
    void complete(UUID userId, String sessionId, String method, String ip, Runnable activate) {
        UserAccount user = tx.execute(status -> {
            Row row = lockForSetup(userId);
            if (row.newPasswordHash() == null) {
                throw ApiException.badRequest("PASSWORD_REQUIRED", "Velg et nytt passord først.");
            }
            accounts.lockRow(userId);
            UserAccount current = activeUser(userId);
            jdbc.sql("DELETE FROM user_credentials WHERE user_entity_user_id IN (SELECT id FROM user_entities WHERE name = ?)")
                .param(userId.toString()).update();
            activate.run();
            if ("PASSKEY".equals(method)) {
                jdbc.sql("DELETE FROM totp_secrets WHERE user_id = ?").param(userId).update();
            }
            jdbc.sql("DELETE FROM recovery_codes WHERE user_id = ?").param(userId).update();
            jdbc.sql("DELETE FROM known_devices WHERE user_id = ?").param(userId).update();
            accounts.changePassword(userId, row.newPasswordHash(), now());
            jdbc.sql("DELETE FROM spring_session WHERE principal_name = ? AND session_id <> ?")
                .params(userId.toString(), sessionId).update();
            finish(row, "COMPLETED", null);
            audit.record(AuditEvent.of("RECOVERY_COMPLETED").actor(userId).ip(ip)
                .detail("recovery", row.id().toString()).detail("method", method));
            return current;
        });
        mailer.send(user.email(), "Innloggingen din er endret", """
            Hei,

            Kontoen din fikk ny innlogging %s.
            De gamle innloggingsmåtene og gjenopprettingskodene er fjernet. Alle andre enheter er logget ut.

            VAR DET IKKE DEG? Ring driftsansvarlig med en gang, så sperrer de kontoen.

            Vi ber aldri om passord eller koder på e-post.
            """.formatted(WHEN.format(now())));
    }

    /** Sann når brukeren nettopp har fullført, så økten kan gjøres om til en vanlig innlogging. */
    boolean justCompleted(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM account_recoveries WHERE user_id = ? AND status = 'COMPLETED' AND finished_at > ?")
            .params(userId, ts(now().minus(AuthSessions.SETUP_TIMEOUT))).query(Long.class).single() > 0;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    void scheduled() {
        jobs.run(JOB);
    }

    /** Varsler drift om nye forespørsler, sender lenker når ventetiden er over, og avslutter det som er utløpt. */
    String runJob() {
        Instant now = now();
        int requests = jdbc.sql("UPDATE account_recoveries SET operator_notified_at = ? WHERE status = 'REQUESTED' AND operator_notified_at IS NULL")
            .param(ts(now)).update();
        if (requests > 0) {
            notifyOperators("Noen har bedt om hjelp til innlogging", """
                En bruker har mistet all innlogging og har bedt om hjelp. Se Drift → Kontoer.

                Ring et nummer du kjenner fra før. Bruk aldri et nummer du har fått på e-post, eller fra noen som ringer deg.""");
        }
        int links = 0;
        int failed = 0;
        if (features.enabledForAll(FEATURE)) {
            for (UUID id : jdbc.sql("SELECT id FROM account_recoveries WHERE status = 'WAITING' AND ready_at <= ?")
                    .param(ts(now)).query(UUID.class).list()) {
                try {
                    links += Boolean.TRUE.equals(tx.execute(status -> sendLink(id, now))) ? 1 : 0;
                } catch (ApiException e) {
                    failed++; // E-posten gikk ikke ut. Ingenting er endret, så neste kjøring prøver igjen.
                }
            }
        }
        int expired = 0;
        for (UUID id : jdbc.sql("""
                SELECT id FROM account_recoveries
                WHERE (status = 'READY' AND link_expires_at <= ?) OR (status = 'REQUESTED' AND requested_at <= ?)""")
                .params(ts(now.minus(AuthSessions.SETUP_TIMEOUT)), ts(now.minus(REQUEST_VALIDITY))).query(UUID.class).list()) {
            expired += Boolean.TRUE.equals(tx.execute(status -> expire(id))) ? 1 : 0;
        }
        return links + " lenker sendt, " + expired + " utløpt" + (failed > 0 ? ", " + failed + " feilet" : "");
    }

    private boolean sendLink(UUID id, Instant now) {
        Row row = lock("id = ?", id).filter(r -> "WAITING".equals(r.status())).orElse(null);
        if (row == null) {
            return false;
        }
        UserAccount user = accounts.findById(row.userId()).filter(UserAccount::active).orElse(null);
        if (user == null) {
            return false; // Sperret av drift. Saken blir stående til den stoppes eller kontoen åpnes.
        }
        String token = token();
        Instant expiresAt = now.plus(LINK_VALIDITY);
        jdbc.sql("UPDATE account_recoveries SET status = 'READY', link_token_hash = ?, link_expires_at = ? WHERE id = ?")
            .params(tokenHash(token), ts(expiresAt), id).update();
        audit.record(AuditEvent.of("RECOVERY_LINK_SENT").actor(user.id()).detail("recovery", id.toString()));
        sendRequired(user.email(), "Nå kan du lage ny innlogging", """
            Hei,

            Ventetiden er over. Åpne lenken og skriv inn engangskoden du fikk på telefon:
            %s

            Lenken virker til %s, og bare én gang.

            VAR DET IKKE DEG? Stopp gjenopprettingen:
            %s

            Vi ber aldri om passord eller koder på e-post.
            """.formatted(url("ny-innlogging", token), WHEN.format(expiresAt), url("stopp", token)));
        return true;
    }

    private boolean expire(UUID id) {
        Row row = lock("id = ?", id).filter(r -> "READY".equals(r.status()) || "REQUESTED".equals(r.status())).orElse(null);
        if (row == null) {
            return false;
        }
        finish(row, "EXPIRED", null);
        audit.record(AuditEvent.of("RECOVERY_EXPIRED").actor(row.userId()).detail("recovery", id.toString()));
        return true;
    }

    private void stop(Row row, String by, UUID actor, String ip) {
        finish(row, "STOPPED", by);
        audit.record(AuditEvent.of("RECOVERY_STOPPED").actor(actor).ip(ip).detail("recovery", row.id().toString()).detail("by", by));
    }

    private void finish(Row row, String status, String stoppedBy) {
        jdbc.sql("""
            UPDATE account_recoveries SET status = ?, stopped_by = ?, finished_at = ?, code_hash = NULL, new_password_hash = NULL
            WHERE id = ?""").params(status, stoppedBy, ts(now()), row.id()).update();
    }

    /** Oppsettet kan fullføres litt etter at lenken er utløpt, så den som er i gang ikke blir avbrutt. */
    private Row lockForSetup(UUID userId) {
        return lock("user_id = ? AND status = 'READY'", userId)
            .filter(r -> r.linkExpiresAt().plus(AuthSessions.SETUP_TIMEOUT).isAfter(now()))
            .orElseThrow(AccountRecoveries::invalidLink);
    }

    private Optional<Row> lockByToken(String token) {
        if (!validToken(token)) {
            return Optional.empty();
        }
        String hash = tokenHash(token);
        return jdbc.sql("SELECT * FROM account_recoveries WHERE status_token_hash = ? OR link_token_hash = ? FOR UPDATE")
            .params(hash, hash).query(AccountRecoveries::map).optional();
    }

    private Optional<Row> lock(String where, UUID id) {
        return jdbc.sql("SELECT * FROM account_recoveries WHERE " + where + " FOR UPDATE").param(id)
            .query(AccountRecoveries::map).optional();
    }

    private UserAccount activeUser(UUID id) {
        return accounts.findById(id).filter(UserAccount::active)
            .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "ACCOUNT_DISABLED", "Kontoen er sperret. Opphev sperringen først."));
    }

    private void notifyOperators(String subject, String text) {
        jdbc.sql("SELECT email FROM users WHERE role = 'OPERATOR' AND status = 'ACTIVE'").query(String.class).list()
            .forEach(email -> mailer.send(email, subject, text));
    }

    private void sendRequired(String to, String subject, String text) {
        try {
            mailer.sendRequired(to, subject, text);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_FAILED",
                "E-posten til brukeren kunne ikke sendes, så ingenting er startet. Prøv igjen om litt.");
        }
    }

    private void requireEnabled() {
        if (!features.enabledForAll(FEATURE)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "RECOVERY_DISABLED",
                "Dette er ikke tilgjengelig akkurat nå. Kontakt driftsansvarlig.");
        }
    }

    private boolean linkExpired(Row row) {
        return "READY".equals(row.status()) && !row.linkExpiresAt().isAfter(now());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** Hemmeligheten står etter #, så den aldri sendes til serveren i adressen og ikke havner i logger. */
    private String url(String page, String token) {
        return baseUrl + "/kom-inn-igjen/" + page + "#" + token;
    }

    private static String token() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Crypto.randomBytes(32));
    }

    private static boolean validToken(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{43}");
    }

    private static String tokenHash(String token) {
        return Crypto.sha256Hex("account-recovery:" + token);
    }

    private String codeHash(UUID id, String code) {
        return hasher.hash("account-recovery:" + id + ":" + code);
    }

    static ApiException invalidLink() {
        return ApiException.unauthorized("RECOVERY_INVALID", "Lenken er utløpt eller virker ikke lenger.");
    }

    private static ApiException changed() {
        return new ApiException(HttpStatus.CONFLICT, "RECOVERY_CHANGED", "Gjenopprettingen er allerede behandlet. Last siden på nytt.");
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Timestamp ready = rs.getTimestamp("ready_at");
        Timestamp expires = rs.getTimestamp("link_expires_at");
        return new Row(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("status"),
            ready == null ? null : ready.toInstant(), expires == null ? null : expires.toInstant(), rs.getString("code_hash"),
            rs.getInt("attempts"), rs.getString("link_token_hash"), rs.getString("new_password_hash"));
    }
}
