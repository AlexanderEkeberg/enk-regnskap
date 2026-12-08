package no.aeregnskap.identity.internal;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.commons.codec.binary.Base32;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.platform.mail.Mailer;

/** Sikkerhetsoppsett: TOTP, passkey-oppsett, gjenopprettingskoder og aktive økter. */
@Service
class SecuritySettingsService {

    static final String ISSUER = "AE Regnskap";

    record TotpSetup(String secret, String otpauthUri) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record SetupResult(String next, List<String> recoveryCodes) {
    }

    /** @param expiresAt når økten utløper uansett aktivitet (innlogging + maks levetid) */
    record SessionInfo(String id, boolean current, Instant loginAt, Instant lastActivity, String userAgent, String ip,
                       Instant expiresAt) {
    }

    private final UserAccounts accounts;
    private final TotpSecrets totp;
    private final RecoveryCodes recoveryCodes;
    private final Passkeys passkeys;
    private final AuthSessions sessions;
    private final AuditLog audit;
    private final Mailer mailer;
    private final PasswordEncoder passwords;
    private final PasswordPolicy policy;
    private final TransactionTemplate tx;
    private final FindByIndexNameSessionRepository<? extends Session> sessionRepository;

    SecuritySettingsService(UserAccounts accounts, TotpSecrets totp, RecoveryCodes recoveryCodes, Passkeys passkeys,
                            AuthSessions sessions, AuditLog audit, Mailer mailer,
                            PasswordEncoder passwords, PasswordPolicy policy, TransactionTemplate tx,
                            FindByIndexNameSessionRepository<? extends Session> sessionRepository) {
        this.accounts = accounts;
        this.totp = totp;
        this.recoveryCodes = recoveryCodes;
        this.passkeys = passkeys;
        this.sessions = sessions;
        this.audit = audit;
        this.mailer = mailer;
        this.passwords = passwords;
        this.policy = policy;
        this.tx = tx;
        this.sessionRepository = sessionRepository;
    }

    /** Lager en ny TOTP-hemmelighet (ubekreftet). Fullt innlogget bruker må ha nylig step-up. */
    TotpSetup startTotp(HttpServletRequest request) {
        AppAuthentication auth = requireSetupOrFull(request);
        return newTotp(totp, auth.user(), sessions.now());
    }

    static TotpSetup newTotp(TotpSecrets totp, no.aeregnskap.identity.CurrentUser user, Instant now) {
        byte[] secret = Crypto.randomBytes(20);
        totp.savePending(user.id(), secret, now);
        String base32 = new Base32().encodeToString(secret).replace("=", "");
        String label = URLEncoder.encode(ISSUER + ":" + user.email(), StandardCharsets.UTF_8).replace("+", "%20");
        String uri = "otpauth://totp/" + label + "?secret=" + base32
            + "&issuer=" + URLEncoder.encode(ISSUER, StandardCharsets.UTF_8).replace("+", "%20")
            + "&algorithm=SHA1&digits=6&period=30";
        return new TotpSetup(base32, uri);
    }

    SetupResult confirmTotp(HttpServletRequest request, HttpServletResponse response, String code) {
        AppAuthentication auth = requireSetupOrFull(request);
        Instant now = sessions.now();
        var pending = totp.findPending(auth.user().id()).orElseThrow(SecuritySettingsService::noPendingTotp);
        OptionalLong step = Totp.verify(pending.secret(), code, now, 0);
        if (step.isEmpty()) {
            throw ApiException.badRequest("INVALID_CODE", "Koden stemmer ikke. Sjekk at klokken på telefonen er riktig.");
        }
        boolean replaced = totp.hasConfirmed(auth.user().id());
        if (!totp.confirm(auth.user().id(), pending, step.getAsLong(), now)) {
            throw noPendingTotp();
        }
        audit.recordNow(AuditEvent.of("TOTP_ENABLED").actor(auth.user().id()).ip(AuthSessions.ip(request)));
        if (auth.stage() == AuthStage.FULL) {
            if (replaced) {
                // Den gamle telefonen kan være mistet, så alt som er innlogget andre steder stenges
                deleteOtherSessions(request, auth);
            }
            notify(mailer, auth.user().email(), auth.user().fullName(),
                replaced ? "Autentiseringsappen er byttet" : "En autentiseringsapp er satt opp",
                replaced ? "Autentiseringsappen på kontoen din ble nettopp byttet. Den gamle virker ikke lenger, og alle andre enheter er logget ut."
                    : "Det ble nettopp satt opp en autentiseringsapp på kontoen din.");
        }
        return finishSetupIfNeeded(request, response, auth);
    }

    /** Kalles etter at første passkey er registrert under oppsett. */
    SetupResult completeSetupWithPasskey(HttpServletRequest request, HttpServletResponse response) {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || auth.stage() != AuthStage.SETUP || "OPERATOR".equals(auth.user().role())) {
            throw ApiException.forbidden("FORBIDDEN", "Ingen oppsett pågår.");
        }
        if (passkeys.count(auth.user().id()) == 0) {
            throw ApiException.badRequest("NO_PASSKEY", "Ingen passkey er registrert ennå.");
        }
        return finishSetupIfNeeded(request, response, auth);
    }

    List<String> regenerateRecoveryCodes(HttpServletRequest request) {
        AppAuthentication auth = requireFull();
        sessions.requireStepUp(request);
        List<String> codes = recoveryCodes.regenerate(auth.user().id(), sessions.now());
        audit.recordNow(AuditEvent.of("RECOVERY_CODES_GENERATED").actor(auth.user().id()).ip(AuthSessions.ip(request)));
        notify(mailer, auth.user().email(), auth.user().fullName(), "Nye gjenopprettingskoder er laget",
            "Det ble nettopp laget nye gjenopprettingskoder for kontoen din. De gamle virker ikke lenger.");
        return codes;
    }

    /** Bytter passord. Krever nylig bekreftelse (step-up), og logger ut alle andre enheter. */
    void changePassword(HttpServletRequest request, String newPassword) {
        AppAuthentication auth = requireFull();
        if ("OPERATOR".equals(auth.user().role())) {
            throw ApiException.forbidden("FORBIDDEN", "Driftskontoen bruker bare passkey.");
        }
        sessions.requireStepUp(request);
        policy.check(newPassword);
        UserAccount user = accounts.findById(auth.user().id()).orElseThrow();
        if (user.passwordHash() != null && passwords.matches(newPassword, user.passwordHash())) {
            throw ApiException.badRequest("PASSWORD_UNCHANGED", "Velg et annet passord enn det du har nå.");
        }
        accounts.changePassword(user.id(), passwords.encode(newPassword), sessions.now());
        int loggedOut = deleteOtherSessions(request, auth);
        request.changeSessionId();
        audit.recordNow(AuditEvent.of("PASSWORD_CHANGED").actor(user.id()).ip(AuthSessions.ip(request))
            .detail("sessionsLoggedOut", loggedOut));
        notify(mailer, user.email(), user.fullName(), "Passordet ditt er byttet",
            "Passordet på kontoen din ble nettopp byttet, og alle andre enheter er logget ut.");
    }

    List<Passkeys.Passkey> listPasskeys() {
        return passkeys.list(requireFull().user().id());
    }

    /** Fjerner en passkey, f.eks. fra en mistet enhet, og logger ut alle andre enheter. Siste innloggingsmåte må stå igjen. */
    void removePasskey(HttpServletRequest request, String id) {
        AppAuthentication auth = requireFull();
        sessions.requireStepUp(request);
        java.util.UUID userId = auth.user().id();
        String label = tx.execute(status -> {
            accounts.lockRow(userId);
            String removed = passkeys.remove(userId, id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PASSKEY_NOT_FOUND", "Fant ikke passkeyen."));
            if (passkeys.count(userId) == 0 && !totp.hasConfirmed(userId)) {
                // Ruller tilbake fjerningen
                throw ApiException.badRequest("LAST_FACTOR",
                    "Dette er den eneste innloggingsmåten din. Legg til en ny passkey eller autentiseringsapp først.");
            }
            return removed;
        });
        deleteOtherSessions(request, auth);
        notify(mailer, auth.user().email(), auth.user().fullName(), "En passkey er fjernet",
            "Passkeyen «%s» ble nettopp fjernet fra kontoen din, og alle andre enheter er logget ut.".formatted(label));
    }

    /** Varsel til eieren når noe som gir tilgang til kontoen endres. */
    static void notify(Mailer mailer, String email, String fullName, String subject, String what) {
        mailer.send(email, subject, """
            Hei %s,

            %s

            Var det deg, trenger du ikke gjøre noe.
            Var det ikke deg: logg inn, gå til Innstillinger → Konto og sikkerhet, bytt passord og lag nye
            gjenopprettingskoder. Kommer du ikke inn, kontakt driftsansvarlig med en gang.
            """.formatted(fullName, what));
    }

    static ApiException noPendingTotp() {
        return ApiException.badRequest("NO_PENDING_TOTP", "Start oppsettet av kodeappen på nytt.");
    }

    Map<String, Object> factors(java.util.UUID userId) {
        return Map.of(
            "totp", totp.hasConfirmed(userId),
            "passkeys", passkeys.count(userId),
            "recoveryCodesLeft", recoveryCodes.remaining(userId));
    }

    List<SessionInfo> listSessions(HttpServletRequest request) {
        AppAuthentication auth = requireFull();
        String currentId = request.getSession().getId();
        List<SessionInfo> list = new ArrayList<>();
        sessionRepository.findByPrincipalName(auth.getName()).forEach((id, s) -> {
            if (s.getAttribute(AuthSessions.ATTR_LOGIN_AT) instanceof Instant loginAt) {
                list.add(new SessionInfo(publicId(id), id.equals(currentId), loginAt,
                    s.getAttribute(AuthSessions.ATTR_LAST_ACTIVITY), s.getAttribute(AuthSessions.ATTR_USER_AGENT),
                    s.getAttribute(AuthSessions.ATTR_IP), loginAt.plus(AuthSessions.MAX_LIFETIME)));
            }
        });
        list.sort(Comparator.comparing(SessionInfo::current).reversed().thenComparing(SessionInfo::lastActivity,
            Comparator.nullsLast(Comparator.reverseOrder())));
        return list;
    }

    /** Logger ut alle andre økter for brukeren. Returnerer antall. */
    int logoutOthers(HttpServletRequest request) {
        AppAuthentication auth = requireFull();
        int count = deleteOtherSessions(request, auth);
        audit.recordNow(AuditEvent.of("OTHER_SESSIONS_LOGGED_OUT").actor(auth.user().id()).ip(AuthSessions.ip(request))
            .detail("count", count));
        return count;
    }

    private int deleteOtherSessions(HttpServletRequest request, AppAuthentication auth) {
        String currentId = request.getSession().getId();
        int count = 0;
        for (String id : sessionRepository.findByPrincipalName(auth.getName()).keySet()) {
            if (!id.equals(currentId)) {
                sessionRepository.deleteById(id);
                count++;
            }
        }
        return count;
    }

    /** Økt-id-er er hemmelige; klienten får bare en avledet id. */
    private static String publicId(String sessionId) {
        return Crypto.sha256Hex("session:" + sessionId).substring(0, 16);
    }

    private SetupResult finishSetupIfNeeded(HttpServletRequest request, HttpServletResponse response, AppAuthentication auth) {
        if (auth.stage() != AuthStage.SETUP) {
            return new SetupResult("DONE", null);
        }
        UserAccount user = accounts.findById(auth.user().id()).orElseThrow();
        List<String> codes = null;
        if (recoveryCodes.remaining(user.id()) == 0) {
            codes = recoveryCodes.regenerate(user.id(), sessions.now());
            audit.recordNow(AuditEvent.of("RECOVERY_CODES_GENERATED").actor(user.id()).ip(AuthSessions.ip(request)));
        }
        sessions.completeLogin(request, response, user, "SETUP");
        return new SetupResult("DONE", codes);
    }

    private AppAuthentication requireSetupOrFull(HttpServletRequest request) {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || (auth.stage() != AuthStage.SETUP && auth.stage() != AuthStage.FULL) || "OPERATOR".equals(auth.user().role())) {
            throw ApiException.forbidden("FORBIDDEN", "Ikke tilgang.");
        }
        if (auth.stage() == AuthStage.FULL) {
            sessions.requireStepUp(request);
        }
        return auth;
    }

    private static AppAuthentication requireFull() {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || auth.stage() != AuthStage.FULL) {
            throw ApiException.forbidden("FORBIDDEN", "Ikke tilgang.");
        }
        return auth;
    }
}
