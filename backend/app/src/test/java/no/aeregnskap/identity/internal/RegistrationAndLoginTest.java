package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Registrering, e-postbekreftelse, oppsett av TOTP og innlogging i to steg. */
class RegistrationAndLoginTest extends IdentityTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Test
    void helFlytFraRegistreringTilInnlogging() {
        Account account = registerWithTotp();
        assertThat(account.recoveryCodes()).hasSize(10).allMatch(c -> c.matches("[A-Z2-9]{5}-[A-Z2-9]{5}-[A-Z2-9]{5}"));

        var status = account.client().get("/api/v1/auth/status");
        assertThat(status.json().get("authenticated").asBoolean()).isTrue();
        assertThat(status.json().get("factors").get("totp").asBoolean()).isTrue();
        assertThat(status.json().get("factors").get("recoveryCodesLeft").asInt()).isEqualTo(10);

        ApiClient other = login(account);
        assertThat(other.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isTrue();

        assertThat(auditCount("USER_REGISTERED", account.email())).isEqualTo(1);
        assertThat(auditCount("EMAIL_VERIFIED", account.email())).isEqualTo(1);
        assertThat(auditCount("TOTP_ENABLED", account.email())).isEqualTo(1);
        assertThat(auditCount("LOGIN_SUCCEEDED", account.email())).isEqualTo(2);
        assertThat(jdbc.sql("SELECT audit_log_verify()").query((rs, n) -> rs.getObject(1)).list().getFirst()).isNull();
    }

    @Test
    void totpHemmelighetenLagresKryptert() {
        Account account = registerWithTotp();
        byte[] stored = jdbc.sql("""
                SELECT t.secret_encrypted FROM totp_secrets t JOIN users u ON u.id = t.user_id WHERE u.email = ?""")
            .param(account.email()).query(byte[].class).single();
        assertThat(stored).isNotEqualTo(account.totpSecret()).hasSizeGreaterThan(account.totpSecret().length);
    }

    @Test
    void eksisterendeEpostGirSammeSvarOgVarselTilEier() {
        Account account = registerWithTotp();
        ApiClient c = client();
        var r = c.post("/api/v1/auth/register", Map.of("fullName", "Noen", "email", account.email(), "password", PASSWORD));
        assertThat(r.status()).isEqualTo(202);
        assertThat(r.next()).isEqualTo("VERIFY_EMAIL");
        assertThat(mail.to(account.email())).anyMatch(m -> m.subject().equals("Du har allerede en konto"));

        // Svarene etterpå er også de samme som for en ny konto
        ApiClient fresh = client();
        String email = uniqueEmail();
        fresh.post("/api/v1/auth/register", Map.of("fullName", "Noen", "email", email, "password", PASSWORD));
        String wrong = mail.latestCode(email).equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 6; i++) {
            var known = c.post("/api/v1/auth/verify-email", Map.of("code", wrong));
            var unknown = fresh.post("/api/v1/auth/verify-email", Map.of("code", wrong));
            assertThat(known.status()).isEqualTo(unknown.status());
            assertThat(known.json()).isEqualTo(unknown.json());
        }
        assertThat(c.post("/api/v1/auth/verify-email/resend").code()).isEqualTo("RESEND_TOO_SOON")
            .isEqualTo(fresh.post("/api/v1/auth/verify-email/resend").code());
    }

    @Test
    void navnMedLenkeAvvises() {
        for (String name : java.util.List.of("Vinn på https://ond.example", "Se www.ond.example", "Ola\nNordmann")) {
            assertThat(client().post("/api/v1/auth/register", Map.of("fullName", name, "email", uniqueEmail(), "password", PASSWORD)).code())
                .isEqualTo("INVALID_NAME");
        }
    }

    @Test
    void forKortPassordAvvises() {
        var r = client().post("/api/v1/auth/register", Map.of("fullName", "A", "email", uniqueEmail(), "password", "kort"));
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.code()).isEqualTo("PASSWORD_TOO_SHORT");
    }

    @Test
    void feilEpostkodeTellesOgLasesEtterFemForsok() {
        ApiClient c = client();
        String email = uniqueEmail();
        c.post("/api/v1/auth/register", Map.of("fullName", "A B", "email", email, "password", PASSWORD));
        String right = mail.latestCode(email);
        String wrong = right.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThat(c.post("/api/v1/auth/verify-email", Map.of("code", wrong)).code()).isEqualTo("INVALID_CODE");
        }
        assertThat(c.post("/api/v1/auth/verify-email", Map.of("code", right)).code()).isEqualTo("CODE_LOCKED");
    }

    @Test
    void epostkodenUtloperEtterFemtenMinutter() {
        ApiClient c = client();
        String email = uniqueEmail();
        c.post("/api/v1/auth/register", Map.of("fullName", "A B", "email", email, "password", PASSWORD));
        clock.advance(Duration.ofMinutes(16));
        assertThat(c.post("/api/v1/auth/verify-email", Map.of("code", mail.latestCode(email))).code())
            .isEqualTo("CODE_EXPIRED");
    }

    @Test
    void feilPassordOgUkjentEpostGirSammeSvar() {
        Account account = registerWithTotp();
        var wrongPassword = client().post("/api/v1/auth/login", Map.of("email", account.email(), "password", "feil-passord-123"));
        var unknown = client().post("/api/v1/auth/login", Map.of("email", uniqueEmail(), "password", "feil-passord-123"));
        assertThat(wrongPassword.status()).isEqualTo(401).isEqualTo(unknown.status());
        assertThat(wrongPassword.json()).isEqualTo(unknown.json());
    }

    @Test
    void passordAleneGirIkkeTilgang() {
        Account account = registerWithTotp();
        ApiClient c = client();
        assertThat(c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD)).next())
            .isEqualTo("SECOND_FACTOR");
        assertThat(c.get("/api/v1/security/sessions").status()).isEqualTo(403);
        assertThat(c.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void andreStegUtloperEtterFemMinutter() {
        Account account = registerWithTotp();
        ApiClient c = client();
        c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        clock.advance(Duration.ofMinutes(6));
        var r = c.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", totp(account.totpSecret())));
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.code()).isEqualTo("LOGIN_EXPIRED");
    }

    @Test
    void sammeTotpKodeKanIkkeBrukesToGanger() {
        Account account = registerWithTotp();
        clock.advance(Duration.ofSeconds(30));
        String code = totp(account.totpSecret());
        ApiClient a = client();
        a.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(a.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", code)).next()).isEqualTo("DONE");
        ApiClient b = client();
        b.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(b.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", code)).code())
            .isEqualTo("INVALID_CODE");
    }

    @Test
    void csrfKreves() {
        ApiClient c = client();
        c.sendCsrf = false;
        var r = c.post("/api/v1/auth/login", Map.of("email", uniqueEmail(), "password", PASSWORD));
        assertThat(r.status()).isEqualTo(403);
    }

    @Test
    void oktCookienErHttpOnlySecureOgStrict() {
        var r = client().post("/api/v1/auth/register", Map.of("fullName", "A B", "email", uniqueEmail(), "password", PASSWORD));
        assertThat(r.setCookies()).anySatisfy(c -> assertThat(c)
            .startsWith("regnskap_session=").contains("HttpOnly").contains("Secure").contains("SameSite=Strict"));
    }

    private long auditCount(String type, String email) {
        return jdbc.sql("""
                SELECT count(*) FROM audit_log a JOIN users u ON u.id = a.actor_user_id
                WHERE a.event_type = ? AND u.email = ?""")
            .params(type, email).query(Long.class).single();
    }
}
