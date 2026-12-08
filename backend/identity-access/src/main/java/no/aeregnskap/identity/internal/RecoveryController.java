package no.aeregnskap.identity.internal;

import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;

/** Endepunktene for {@link AccountRecoveries}. Lenkene sendes alltid i innholdet, aldri i adressen. */
@RestController
class RecoveryController {

    record EmailRequest(String email) {
    }

    record TokenRequest(String token) {
    }

    record RedeemRequest(String token, String code) {
    }

    record PasswordRequest(String password) {
    }

    record CodeRequest(String code) {
    }

    private final AccountRecoveries recoveries;
    private final AuthSessions sessions;
    private final UserAccounts accounts;
    private final TotpSecrets totp;
    private final RecoveryCodes recoveryCodes;
    private final PasswordPolicy policy;
    private final PasswordEncoder passwords;
    private final AuditLog audit;

    RecoveryController(AccountRecoveries recoveries, AuthSessions sessions, UserAccounts accounts, TotpSecrets totp,
                       RecoveryCodes recoveryCodes, PasswordPolicy policy, PasswordEncoder passwords, AuditLog audit) {
        this.recoveries = recoveries;
        this.sessions = sessions;
        this.accounts = accounts;
        this.totp = totp;
        this.recoveryCodes = recoveryCodes;
        this.policy = policy;
        this.passwords = passwords;
        this.audit = audit;
    }

    /* ---------- Uten innlogging ---------- */

    @PostMapping("/api/v1/auth/recovery/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void request(HttpServletRequest request, @RequestBody EmailRequest body) {
        recoveries.request(body.email(), AuthSessions.ip(request));
    }

    @PostMapping("/api/v1/auth/recovery/status")
    AccountRecoveries.State status(@RequestBody TokenRequest body) {
        return recoveries.state(body.token()).orElseThrow(AccountRecoveries::invalidLink);
    }

    @PostMapping("/api/v1/auth/recovery/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void stop(HttpServletRequest request, @RequestBody TokenRequest body) {
        recoveries.stopByUser(body.token(), AuthSessions.ip(request));
    }

    @PostMapping("/api/v1/auth/recovery/redeem")
    LoginService.Next redeem(HttpServletRequest request, HttpServletResponse response, @RequestBody RedeemRequest body) {
        UserAccount user = recoveries.redeem(body.token(), body.code(), AuthSessions.ip(request));
        sessions.clear(request);
        sessions.setStage(request, response, user.toCurrentUser(), AuthStage.RECOVERY);
        return new LoginService.Next("RECOVERY_SETUP", null, null);
    }

    /* ---------- Nytt oppsett, bare i trinnet RECOVERY ---------- */

    @PostMapping("/api/v1/auth/recovery/setup/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void password(@RequestBody PasswordRequest body) {
        UUID userId = recovering();
        policy.check(body.password());
        recoveries.savePassword(userId, passwords.encode(body.password()));
    }

    @PostMapping("/api/v1/auth/recovery/setup/totp")
    SecuritySettingsService.TotpSetup startTotp() {
        recovering();
        return SecuritySettingsService.newTotp(totp, AuthSessions.current().user(), sessions.now());
    }

    @PostMapping("/api/v1/auth/recovery/setup/totp/confirm")
    SecuritySettingsService.SetupResult confirmTotp(HttpServletRequest request, HttpServletResponse response,
                                                    @RequestBody CodeRequest body) {
        UUID userId = recovering();
        var pending = totp.findPending(userId).orElseThrow(SecuritySettingsService::noPendingTotp);
        OptionalLong step = Totp.verify(pending.secret(), body.code(), sessions.now(), 0);
        if (step.isEmpty()) {
            throw ApiException.badRequest("INVALID_CODE", "Koden stemmer ikke. Sjekk at klokken på telefonen er riktig.");
        }
        recoveries.complete(userId, request.getSession().getId(), "TOTP", AuthSessions.ip(request), () -> {
            if (!totp.confirm(userId, pending, step.getAsLong(), sessions.now())) {
                throw SecuritySettingsService.noPendingTotp();
            }
        });
        return login(request, response, userId);
    }

    /** Etter at den nye passkeyen er lagret. Selve byttet skjedde da (se {@link SecurityConfig}). */
    @PostMapping("/api/v1/auth/recovery/setup/finish")
    SecuritySettingsService.SetupResult finish(HttpServletRequest request, HttpServletResponse response) {
        UUID userId = recovering();
        if (!recoveries.justCompleted(userId)) {
            throw ApiException.badRequest("NO_PASSKEY", "Ingen ny passkey er registrert ennå.");
        }
        return login(request, response, userId);
    }

    private SecuritySettingsService.SetupResult login(HttpServletRequest request, HttpServletResponse response, UUID userId) {
        UserAccount user = accounts.findById(userId).filter(UserAccount::active).orElseThrow(AccountRecoveries::invalidLink);
        List<String> codes = recoveryCodes.regenerate(userId, sessions.now());
        audit.recordNow(AuditEvent.of("RECOVERY_CODES_GENERATED").actor(userId).ip(AuthSessions.ip(request)));
        sessions.completeLogin(request, response, user, "RECOVERY");
        return new SecuritySettingsService.SetupResult("DONE", codes);
    }

    private static UUID recovering() {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || auth.stage() != AuthStage.RECOVERY || !"USER".equals(auth.user().role())) {
            throw ApiException.forbidden("FORBIDDEN", "Ikke tilgang.");
        }
        return auth.user().id();
    }

    /* ---------- Drift ---------- */

    /** Krever ny bekreftelse med driftskontoens passkey. Koden i svaret vises én gang og kan ikke hentes igjen. */
    @PostMapping("/api/v1/operations/recoveries/{id}/confirm")
    AccountRecoveries.Confirmed confirm(HttpServletRequest request, @PathVariable UUID id) {
        UUID operator = operator();
        sessions.requireStepUp(request);
        return recoveries.confirm(operator, id, AuthSessions.ip(request));
    }

    @PostMapping("/api/v1/operations/recoveries/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void stopByOperator(HttpServletRequest request, @PathVariable UUID id) {
        recoveries.stopByOperator(operator(), id, AuthSessions.ip(request));
    }

    private static UUID operator() {
        AppAuthentication auth = AuthSessions.current();
        if (auth == null || auth.stage() != AuthStage.FULL || !"OPERATOR".equals(auth.user().role())) {
            throw ApiException.forbidden("FORBIDDEN", "Drift krever driftskonto.");
        }
        return auth.user().id();
    }
}
