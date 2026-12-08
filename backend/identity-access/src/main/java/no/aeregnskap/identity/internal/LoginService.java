package no.aeregnskap.identity.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.platform.mail.Mailer;

/**
 * Innlogging i to steg: passord, deretter TOTP eller gjenopprettingskode. Passkey går utenom
 * (se {@link WebAuthnHandlers}). Aldri e-postkode som andre faktor.
 */
@Service
class LoginService {

    /** Svaret til frontend: hva som er neste steg. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Next(String next, List<String> methods, Boolean passkeyAvailable) {
        static Next done() {
            return new Next("DONE", null, null);
        }
    }

    private final UserAccounts accounts;
    private final TotpSecrets totp;
    private final RecoveryCodes recoveryCodes;
    private final Passkeys passkeys;
    private final EmailVerifications verifications;
    private final PasswordEncoder passwords;
    private final AuthSessions sessions;
    private final AuditLog audit;
    private final Mailer mailer;
    private final String dummyHash;
    /** Feilforsøk på e-poster uten konto, så de «låses» likt som ekte kontoer. Nøkkelen er en hash av e-posten. */
    private final Cache<String, Integer> unknownFailures = Caffeine.newBuilder()
        .expireAfterWrite(UserAccounts.LOCK_DURATION).maximumSize(10_000).build();

    LoginService(UserAccounts accounts, TotpSecrets totp, RecoveryCodes recoveryCodes, Passkeys passkeys,
                 EmailVerifications verifications, PasswordEncoder passwords, AuthSessions sessions,
                 AuditLog audit, Mailer mailer) {
        this.accounts = accounts;
        this.totp = totp;
        this.recoveryCodes = recoveryCodes;
        this.passkeys = passkeys;
        this.verifications = verifications;
        this.passwords = passwords;
        this.sessions = sessions;
        this.audit = audit;
        this.mailer = mailer;
        // Brukes når e-posten ikke finnes, så svartiden ikke avslører om kontoen finnes.
        this.dummyHash = passwords.encode("ingen-bruker-" + Crypto.randomCode(12));
    }

    Next password(HttpServletRequest request, HttpServletResponse response, String email, String password) {
        Instant now = sessions.now();
        Optional<UserAccount> found = accounts.findByEmail(email);
        if (found.isEmpty() || found.get().passwordHash() == null || "OPERATOR".equals(found.get().role())) {
            String key = Crypto.sha256Hex(UserAccounts.normalizeEmail(email));
            Integer failures = unknownFailures.getIfPresent(key);
            if (failures != null && failures >= UserAccounts.MAX_FAILURES) {
                throw ApiException.tooManyAttempts();
            }
            unknownFailures.asMap().merge(key, 1, Integer::sum);
            passwords.matches(password == null ? "" : password, dummyHash);
            audit.recordNow(AuditEvent.of("LOGIN_FAILED").ip(AuthSessions.ip(request)).detail("reason", "unknown_user"));
            throw invalidCredentials();
        }
        UserAccount user = found.get();
        if (user.lockedAt(now)) {
            audit.recordNow(AuditEvent.of("LOGIN_FAILED").actor(user.id()).ip(AuthSessions.ip(request)).detail("reason", "locked"));
            throw ApiException.tooManyAttempts();
        }
        if (!matches(user, password) || !user.active()) {
            failure(request, user, "password");
            throw invalidCredentials();
        }
        if (!user.emailVerified()) {
            sessions.clear(request);
            request.getSession(true).setAttribute(AuthSessions.ATTR_PENDING_VERIFICATION, user.id());
            if (!verifications.recentlySent(user.id(), now)) {
                RegistrationService.sendCode(mailer, user, verifications.create(user.id(), now));
            }
            return new Next("VERIFY_EMAIL", null, null);
        }
        boolean hasTotp = totp.hasConfirmed(user.id());
        boolean hasPasskey = passkeys.count(user.id()) > 0;
        // Passord alene gir bare tilgang til oppsett for kontoer som aldri har vært sikret
        if (!hasTotp && !hasPasskey && recoveryCodes.remaining(user.id()) == 0) {
            sessions.setStage(request, response, user.toCurrentUser(), AuthStage.SETUP);
            audit.recordNow(AuditEvent.of("LOGIN_SETUP_REQUIRED").actor(user.id()).ip(AuthSessions.ip(request)));
            return new Next("SETUP_SECOND_FACTOR", null, null);
        }
        sessions.setStage(request, response, user.toCurrentUser(), AuthStage.SECOND_FACTOR);
        List<String> methods = new ArrayList<>();
        if (hasTotp) {
            methods.add("TOTP");
        }
        methods.add("RECOVERY_CODE");
        return new Next("SECOND_FACTOR", methods, hasPasskey);
    }

    Next secondFactor(HttpServletRequest request, HttpServletResponse response, String method, String code) {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || auth.stage() != AuthStage.SECOND_FACTOR) {
            throw ApiException.unauthorized("LOGIN_EXPIRED", "Innloggingen tok for lang tid. Start på nytt.");
        }
        Instant now = sessions.now();
        UserAccount user = accounts.findById(auth.user().id()).orElseThrow(LoginService::invalidCredentials);
        if (user.lockedAt(now) || !user.active()) {
            sessions.clear(request);
            throw ApiException.tooManyAttempts();
        }
        boolean ok = switch (method == null ? "" : method) {
            case "TOTP" -> verifyTotp(user, code, now);
            case "RECOVERY_CODE" -> recoveryCodes.consume(user.id(), code, now);
            default -> throw ApiException.badRequest("BAD_REQUEST", "Ukjent metode.");
        };
        if (!ok) {
            boolean locked = failure(request, user, method.toLowerCase(java.util.Locale.ROOT));
            if (locked) {
                sessions.clear(request);
                throw ApiException.tooManyAttempts();
            }
            throw ApiException.unauthorized("INVALID_CODE", "Koden stemmer ikke. Prøv igjen.");
        }
        if ("RECOVERY_CODE".equals(method)) {
            int left = recoveryCodes.remaining(user.id());
            audit.recordNow(AuditEvent.of("RECOVERY_CODE_USED").actor(user.id()).ip(AuthSessions.ip(request))
                .detail("remaining", left));
            mailer.send(user.email(), "En gjenopprettingskode er brukt", """
                Hei %s,

                En av gjenopprettingskodene dine ble nettopp brukt til å logge inn. Du har %d igjen.
                Var det ikke deg, bytt passord og lag nye koder under Innstillinger → Konto og sikkerhet.
                """.formatted(user.fullName(), left));
        }
        sessions.completeLogin(request, response, user, method);
        return Next.done();
    }

    /** Låser opp en låst økt med passord. */
    Next unlock(HttpServletRequest request, HttpServletResponse response, String password) {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || auth.stage() != AuthStage.FULL) {
            throw ApiException.unauthorized("UNAUTHENTICATED", "Du er ikke logget inn.");
        }
        UserAccount user = verifyPasswordForCurrent(request, auth, password);
        sessions.reauthenticated(request, response, user, "PASSWORD");
        return Next.done();
    }

    /** Step-up: passord og (hvis satt opp) TOTP-kode. Passkey-brukere kan i stedet bruke passkey. */
    void stepUp(HttpServletRequest request, HttpServletResponse response, String password, String code) {
        AppAuthentication auth = AuthSessions.current();
        UserAccount user = verifyPasswordForCurrent(request, auth, password);
        if (totp.hasConfirmed(user.id())) {
            if (!verifyTotp(user, code, sessions.now())) {
                failure(request, user, "totp");
                throw ApiException.unauthorized("INVALID_CODE", "Koden stemmer ikke. Prøv igjen.");
            }
        } else {
            throw ApiException.badRequest("USE_PASSKEY", "Bekreft med passkey.");
        }
        sessions.reauthenticated(request, response, user, "PASSWORD_TOTP");
    }

    private UserAccount verifyPasswordForCurrent(HttpServletRequest request, AppAuthentication auth, String password) {
        Instant now = sessions.now();
        UserAccount user = accounts.findById(auth.user().id()).orElseThrow(LoginService::invalidCredentials);
        if (user.lockedAt(now) || !user.active()) {
            sessions.clear(request);
            throw ApiException.tooManyAttempts();
        }
        if ("OPERATOR".equals(user.role())) {
            throw ApiException.badRequest("USE_PASSKEY", "Driftskontoen krever passkey.");
        }
        if (!matches(user, password)) {
            if (failure(request, user, "password")) {
                sessions.clear(request);
                throw ApiException.tooManyAttempts();
            }
            throw ApiException.unauthorized("INVALID_PASSWORD", "Feil passord.");
        }
        return user;
    }

    /** Sjekker passordet. Er det lagret med en eldre og svakere innstilling, lagres det på nytt med dagens. */
    private boolean matches(UserAccount user, String password) {
        if (password == null || user.passwordHash() == null || !passwords.matches(password, user.passwordHash())) {
            return false;
        }
        if (passwords.upgradeEncoding(user.passwordHash())) {
            accounts.upgradePasswordHash(user.id(), user.passwordHash(), passwords.encode(password));
        }
        return true;
    }

    boolean verifyTotp(UserAccount user, String code, Instant now) {
        var secret = totp.findConfirmed(user.id());
        if (secret.isEmpty()) {
            return false;
        }
        OptionalLong step = Totp.verify(secret.get().secret(), code, now, secret.get().lastUsedStep());
        return step.isPresent() && totp.markUsed(user.id(), step.getAsLong());
    }

    /** Registrerer en feil. Returnerer true hvis kontoen ble låst nå. */
    private boolean failure(HttpServletRequest request, UserAccount user, String factor) {
        Optional<Instant> lockedUntil = accounts.recordFailure(user.id(), sessions.now());
        audit.recordNow(AuditEvent.of("LOGIN_FAILED").actor(user.id()).ip(AuthSessions.ip(request)).detail("factor", factor));
        if (lockedUntil.isPresent()) {
            audit.recordNow(AuditEvent.of("ACCOUNT_LOCKED").actor(user.id()).ip(AuthSessions.ip(request))
                .detail("until", lockedUntil.get().toString()));
            mailer.send(user.email(), "Kontoen din er midlertidig låst", """
                Hei %s,

                Det har vært %d mislykkede innloggingsforsøk på kontoen din, så den er låst i %d minutter.
                Var det ikke deg, bør du bytte passord når låsen er opphevet.
                """.formatted(user.fullName(), UserAccounts.MAX_FAILURES, UserAccounts.LOCK_DURATION.toMinutes()));
            return true;
        }
        return false;
    }

    private static ApiException invalidCredentials() {
        return ApiException.unauthorized("INVALID_CREDENTIALS", "Feil e-post eller passord.");
    }
}
