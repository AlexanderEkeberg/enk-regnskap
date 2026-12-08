package no.aeregnskap.identity.internal;

import java.sql.Timestamp;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;

@RestController
class OperatorEnrollment {

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final UserAccounts accounts;
    private final Passkeys passkeys;
    private final AuthSessions sessions;
    private final AuditLog audit;

    OperatorEnrollment(JdbcClient jdbc, TransactionTemplate transaction, UserAccounts accounts,
                       Passkeys passkeys, AuthSessions sessions, AuditLog audit) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.accounts = accounts;
        this.passkeys = passkeys;
        this.sessions = sessions;
        this.audit = audit;
    }

    record EnrollmentRequest(String token) {
    }

    @PostMapping("/api/v1/auth/operator-enrollment")
    LoginService.Next enroll(HttpServletRequest request, HttpServletResponse response, @RequestBody EnrollmentRequest body) {
        String token = body.token() == null ? "" : body.token().strip();
        if (!token.matches("[a-f0-9]{64}")) {
            throw invalidToken();
        }
        UserAccount user = transaction.execute(status -> {
            Timestamp now = Timestamp.from(sessions.now());
            UUID userId = jdbc.sql("""
                UPDATE operator_enrollments e
                SET used_at = ?
                FROM users u
                WHERE e.user_id = u.id AND e.token_hash = ? AND e.expires_at > ? AND e.used_at IS NULL
                    AND u.role = 'OPERATOR' AND u.status = 'ACTIVE' AND u.password_hash IS NULL
                RETURNING e.user_id
                """).params(now, Crypto.sha256Hex(token), now).query(UUID.class).optional()
                .orElseThrow(OperatorEnrollment::invalidToken);
            UserAccount operator = accounts.findById(userId).orElseThrow(OperatorEnrollment::invalidToken);
            if (passkeys.count(userId) != 0) {
                throw invalidToken();
            }
            passkeys.ensureUserEntity(userId, operator.email());
            audit.record(AuditEvent.of("OPERATOR_ENROLLMENT_STARTED").actor(userId).ip(AuthSessions.ip(request)));
            return operator;
        });
        sessions.clear(request);
        sessions.setStage(request, response, user.toCurrentUser(), AuthStage.SETUP);
        return new LoginService.Next("SETUP_SECOND_FACTOR", null, null);
    }

    private static ApiException invalidToken() {
        return ApiException.unauthorized("INVALID_OPERATOR_TOKEN", "Engangskoden er ugyldig, brukt eller utløpt.");
    }
}
