package no.aeregnskap.identity.internal;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.platform.mail.Mailer;

/**
 * Registrering og e-postbekreftelse. Svaret er det samme enten e-posten er i bruk eller ikke,
 * så ingen kan finne ut hvem som har konto.
 */
@Service
class RegistrationService {

    /** Navnet settes inn i e-post til en adresse som ikke er bekreftet ennå, så lenker og linjeskift avvises. */
    private static final Pattern UNSAFE_NAME = Pattern.compile("[\\p{Cntrl}<>]|://|www\\.", Pattern.CASE_INSENSITIVE);
    private static final String ATTR_DECOY_AT = "regnskap.decoyAt";
    private static final String ATTR_DECOY_ATTEMPTS = "regnskap.decoyAttempts";
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]{2,}$");

    private final UserAccounts accounts;
    private final EmailVerifications verifications;
    private final PasswordPolicy policy;
    private final PasswordEncoder passwords;
    private final Passkeys passkeys;
    private final AuthSessions sessions;
    private final AuditLog audit;
    private final Mailer mailer;
    private final TransactionTemplate tx;

    RegistrationService(UserAccounts accounts, EmailVerifications verifications, PasswordPolicy policy,
                        PasswordEncoder passwords, Passkeys passkeys, AuthSessions sessions, AuditLog audit,
                        Mailer mailer, TransactionTemplate tx) {
        this.accounts = accounts;
        this.verifications = verifications;
        this.policy = policy;
        this.passwords = passwords;
        this.passkeys = passkeys;
        this.sessions = sessions;
        this.audit = audit;
        this.mailer = mailer;
        this.tx = tx;
    }

    void register(HttpServletRequest request, String fullName, String email, String password) {
        validate(fullName, email, password);
        Instant now = sessions.now();
        String normalized = UserAccounts.normalizeEmail(email);
        sessions.clear(request);

        // Hashes før oppslaget, så svartiden er lik enten e-posten er i bruk eller ikke
        String hash = passwords.encode(password);
        var existing = accounts.findByEmail(normalized);
        if (existing.isPresent()) {
            // Samme svar som ny konto. Eieren får beskjed på e-post.
            audit.recordNow(AuditEvent.of("REGISTRATION_EXISTING_EMAIL").actor(existing.get().id()).ip(AuthSessions.ip(request)));
            mailer.send(normalized, "Du har allerede en konto", """
                Hei,

                Noen prøvde å opprette en konto i AE Regnskap med denne e-postadressen, men du har allerede en.
                Logg inn som vanlig. Har du glemt hvordan, bruk «Kom inn igjen» på innloggingssiden.
                Var det ikke deg, kan du se bort fra denne e-posten.
                """);
            startDecoy(request, now);
            return;
        }

        UserAccount user;
        try {
            user = tx.execute(status -> {
                UUID id = accounts.create(normalized, fullName, hash);
                passkeys.ensureUserEntity(id, normalized);
                audit.record(AuditEvent.of("USER_REGISTERED").actor(id).ip(AuthSessions.ip(request)));
                return accounts.findById(id).orElseThrow();
            });
        } catch (DuplicateKeyException e) {
            // Registrert samtidig fra et annet sted. Behandles som eksisterende e-post.
            startDecoy(request, now);
            return;
        }
        sendCode(mailer, user, verifications.create(user.id(), now));
        request.getSession(true).setAttribute(AuthSessions.ATTR_PENDING_VERIFICATION, user.id());
    }

    LoginService.Next verifyEmail(HttpServletRequest request, HttpServletResponse response, String code) {
        UUID userId = pendingUser(request);
        Instant now = sessions.now();
        var result = accounts.findById(userId).isPresent() ? verifications.verify(userId, code, now) : decoyResult(request, now);
        switch (result) {
            case OK -> { }
            case INVALID -> throw ApiException.badRequest("INVALID_CODE", "Koden stemmer ikke. Prøv igjen.");
            case EXPIRED -> throw ApiException.badRequest("CODE_EXPIRED", "Koden er utløpt. Be om en ny.");
            case TOO_MANY_ATTEMPTS -> throw ApiException.badRequest("CODE_LOCKED", "For mange forsøk. Be om en ny kode.");
        }
        accounts.markEmailVerified(userId, now);
        UserAccount user = accounts.findById(userId).orElseThrow();
        audit.recordNow(AuditEvent.of("EMAIL_VERIFIED").actor(userId).ip(AuthSessions.ip(request)));
        sessions.setStage(request, response, user.toCurrentUser(), AuthStage.SETUP);
        return new LoginService.Next("SETUP_SECOND_FACTOR", null, null);
    }

    void resendCode(HttpServletRequest request) {
        UUID userId = pendingUser(request);
        Instant now = sessions.now();
        var user = accounts.findById(userId);
        if (user.isEmpty()) {
            if (decoyStarted(request).plus(EmailVerifications.RESEND_INTERVAL).isAfter(now)) {
                throw resendTooSoon();
            }
            startDecoy(request, now);
            return;
        }
        if (user.get().emailVerified()) {
            return;
        }
        if (verifications.recentlySent(userId, now)) {
            throw resendTooSoon();
        }
        sendCode(mailer, user.get(), verifications.create(userId, now));
    }

    /**
     * E-posten er allerede i bruk: økten peker på en bruker som ikke finnes, og svarene på kode og ny kode
     * er de samme som for en ny konto. Ellers kunne noen funnet ut hvem som har konto.
     */
    private static void startDecoy(HttpServletRequest request, Instant now) {
        var session = request.getSession(true);
        session.setAttribute(AuthSessions.ATTR_PENDING_VERIFICATION, UUID.randomUUID());
        session.setAttribute(ATTR_DECOY_AT, now);
        session.setAttribute(ATTR_DECOY_ATTEMPTS, 0);
    }

    private static Instant decoyStarted(HttpServletRequest request) {
        return request.getSession().getAttribute(ATTR_DECOY_AT) instanceof Instant at ? at : Instant.EPOCH;
    }

    private static EmailVerifications.Result decoyResult(HttpServletRequest request, Instant now) {
        if (decoyStarted(request).plus(EmailVerifications.VALIDITY).isBefore(now)) {
            return EmailVerifications.Result.EXPIRED;
        }
        int attempts = request.getSession().getAttribute(ATTR_DECOY_ATTEMPTS) instanceof Integer n ? n : 0;
        if (attempts >= EmailVerifications.MAX_ATTEMPTS) {
            return EmailVerifications.Result.TOO_MANY_ATTEMPTS;
        }
        request.getSession().setAttribute(ATTR_DECOY_ATTEMPTS, attempts + 1);
        return EmailVerifications.Result.INVALID;
    }

    private static ApiException resendTooSoon() {
        return new ApiException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "RESEND_TOO_SOON",
            "Vent et minutt før du ber om en ny kode.");
    }

    private static UUID pendingUser(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute(AuthSessions.ATTR_PENDING_VERIFICATION) instanceof UUID id)) {
            throw ApiException.unauthorized("NO_PENDING_VERIFICATION", "Start registreringen eller innloggingen på nytt.");
        }
        return id;
    }

    static void sendCode(Mailer mailer, UserAccount user, String code) {
        mailer.send(user.email(), "Bekreftelseskode: " + code, """
            Hei %s,

            Koden din er: %s

            Den gjelder i 15 minutter. Har du ikke bedt om den, kan du se bort fra denne e-posten.
            """.formatted(user.fullName(), code));
    }

    private void validate(String fullName, String email, String password) {
        if (fullName == null || fullName.isBlank() || fullName.length() > 200 || UNSAFE_NAME.matcher(fullName).find()) {
            throw ApiException.badRequest("INVALID_NAME", "Skriv inn navnet ditt.");
        }
        if (email == null || email.length() > 254 || !EMAIL.matcher(email.trim()).matches()) {
            throw ApiException.badRequest("INVALID_EMAIL", "Skriv inn en gyldig e-postadresse.");
        }
        policy.check(password);
    }
}
