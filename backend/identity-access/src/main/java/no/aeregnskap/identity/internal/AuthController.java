package no.aeregnskap.identity.internal;

import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import no.aeregnskap.platform.SystemNotices;

/** Registrering, e-postbekreftelse, innlogging i steg, opplåsing og status. */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    record RegisterRequest(String fullName, String email, String password) {
    }

    record CodeRequest(String code) {
    }

    record LoginRequest(String email, String password) {
    }

    record SecondFactorRequest(String method, String code) {
    }

    record PasswordRequest(String password) {
    }

    private final RegistrationService registration;
    private final LoginService login;
    private final SecuritySettingsService settings;
    private final SystemNotices notices;

    AuthController(RegistrationService registration, LoginService login, SecuritySettingsService settings,
                   SystemNotices notices) {
        this.notices = notices;
        this.registration = registration;
        this.login = login;
        this.settings = settings;
    }

    /** Gir CSRF-token (og setter XSRF-TOKEN-cookien). Frontend kaller dette ved oppstart. */
    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    @GetMapping("/status")
    Map<String, Object> status(HttpServletRequest request) {
        Map<String, Object> result = new LinkedHashMap<>();
        AppAuthentication auth = AuthSessions.current();
        result.put("authenticated", auth != null && auth.stage() == AuthStage.FULL);
        result.put("stage", auth == null ? null : auth.stage().name());
        var session = request.getSession(false);
        result.put("locked", session != null && Boolean.TRUE.equals(session.getAttribute(AuthSessions.ATTR_LOCKED)));
        result.put("pendingEmailVerification", auth == null && session != null
            && session.getAttribute(AuthSessions.ATTR_PENDING_VERIFICATION) != null);
        var notice = notices.current();
        result.put("maintenance", notice.maintenance());
        if (notice.banner() != null) {
            result.put("banner", notice.banner());
        }
        if (auth != null) {
            result.put("user", Map.of("id", auth.user().id(), "email", auth.user().email(),
                "fullName", auth.user().fullName(), "role", auth.user().role()));
            if (auth.stage() == AuthStage.SETUP || auth.stage() == AuthStage.FULL) {
                result.put("factors", settings.factors(auth.user().id()));
            }
        }
        return result;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.ACCEPTED)
    LoginService.Next register(HttpServletRequest request, @RequestBody RegisterRequest body) {
        registration.register(request, body.fullName(), body.email(), body.password());
        return new LoginService.Next("VERIFY_EMAIL", null, null);
    }

    @PostMapping("/verify-email")
    LoginService.Next verifyEmail(HttpServletRequest request, HttpServletResponse response, @RequestBody CodeRequest body) {
        return registration.verifyEmail(request, response, body.code());
    }

    @PostMapping("/verify-email/resend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resend(HttpServletRequest request) {
        registration.resendCode(request);
    }

    @PostMapping("/login")
    LoginService.Next login(HttpServletRequest request, HttpServletResponse response, @RequestBody LoginRequest body) {
        return login.password(request, response, body.email(), body.password());
    }

    @PostMapping("/login/second-factor")
    LoginService.Next secondFactor(HttpServletRequest request, HttpServletResponse response,
                                   @RequestBody SecondFactorRequest body) {
        return login.secondFactor(request, response, body.method(), body.code());
    }

    @PostMapping("/unlock")
    LoginService.Next unlock(HttpServletRequest request, HttpServletResponse response, @RequestBody PasswordRequest body) {
        return login.unlock(request, response, body.password());
    }
}
