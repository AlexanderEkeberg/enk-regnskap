package no.aeregnskap.identity.internal;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Konto og sikkerhet: TOTP, passkey-oppsett, step-up, gjenopprettingskoder og økter. */
@RestController
@RequestMapping("/api/v1/security")
class SecurityController {

    record CodeRequest(String code) {
    }

    record StepUpRequest(String password, String code) {
    }

    record NewPasswordRequest(String newPassword) {
    }

    private final SecuritySettingsService settings;
    private final LoginService login;

    SecurityController(SecuritySettingsService settings, LoginService login) {
        this.settings = settings;
        this.login = login;
    }

    @PostMapping("/totp/setup")
    SecuritySettingsService.TotpSetup startTotp(HttpServletRequest request) {
        return settings.startTotp(request);
    }

    @PostMapping("/totp/confirm")
    SecuritySettingsService.SetupResult confirmTotp(HttpServletRequest request, HttpServletResponse response,
                                                    @RequestBody CodeRequest body) {
        return settings.confirmTotp(request, response, body.code());
    }

    @PostMapping("/setup/complete")
    SecuritySettingsService.SetupResult completeSetup(HttpServletRequest request, HttpServletResponse response) {
        return settings.completeSetupWithPasskey(request, response);
    }

    @PostMapping("/step-up")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void stepUp(HttpServletRequest request, HttpServletResponse response, @RequestBody StepUpRequest body) {
        login.stepUp(request, response, body.password(), body.code());
    }

    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(HttpServletRequest request, @RequestBody NewPasswordRequest body) {
        settings.changePassword(request, body.newPassword());
    }

    @PostMapping("/recovery-codes")
    Map<String, List<String>> regenerateRecoveryCodes(HttpServletRequest request) {
        return Map.of("recoveryCodes", settings.regenerateRecoveryCodes(request));
    }

    @GetMapping("/passkeys")
    List<Passkeys.Passkey> passkeys() {
        return settings.listPasskeys();
    }

    @PostMapping("/passkeys/{id}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removePasskey(HttpServletRequest request, @PathVariable String id) {
        settings.removePasskey(request, id);
    }

    @GetMapping("/sessions")
    List<SecuritySettingsService.SessionInfo> sessions(HttpServletRequest request) {
        return settings.listSessions(request);
    }

    @PostMapping("/sessions/logout-others")
    Map<String, Integer> logoutOthers(HttpServletRequest request) {
        return Map.of("count", settings.logoutOthers(request));
    }
}
