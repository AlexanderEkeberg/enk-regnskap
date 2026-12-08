package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.codec.binary.Base32;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import no.aeregnskap.PostgresIntegrationTest;
import no.aeregnskap.TestBeans;

/** Felles hjelpere for testene av innlogging. */
abstract class IdentityTestSupport extends PostgresIntegrationTest {

    static final String PASSWORD = "et-langt-og-godt-passord";

    @Autowired
    MockMvc mvc;

    @Autowired
    TestBeans.MutableClock clock;

    @Autowired
    TestBeans.CapturingMailer mail;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    ApiClient client() {
        return new ApiClient(mvc);
    }

    static String uniqueEmail() {
        return "bruker-" + UUID.randomUUID().toString().substring(0, 8) + "@test.no";
    }

    /** En bruker som har registrert seg, bekreftet e-post og satt opp TOTP. */
    record Account(String email, byte[] totpSecret, List<String> recoveryCodes, ApiClient client) {
    }

    Account registerWithTotp() {
        ApiClient c = client();
        String email = uniqueEmail();
        var r = c.post("/api/v1/auth/register", Map.of("fullName", "Test Testesen", "email", email, "password", PASSWORD));
        assertThat(r.status()).isEqualTo(202);
        r = c.post("/api/v1/auth/verify-email", Map.of("code", mail.latestCode(email)));
        assertThat(r.next()).isEqualTo("SETUP_SECOND_FACTOR");
        r = c.post("/api/v1/security/totp/setup");
        assertThat(r.status()).isEqualTo(200);
        byte[] secret = new Base32().decode(r.json().get("secret").asString());
        r = c.post("/api/v1/security/totp/confirm", Map.of("code", totp(secret)));
        assertThat(r.status()).isEqualTo(200);
        List<String> codes = new ArrayList<>();
        r.json().get("recoveryCodes").forEach(n -> codes.add(n.asString()));
        return new Account(email, secret, codes, c);
    }

    /** Logger inn med passord + TOTP i en ny «nettleser». Spoler 30 s fram så koden ikke er brukt før. */
    ApiClient login(Account account) {
        ApiClient c = client();
        loginWith(c, account);
        return c;
    }

    void loginWith(ApiClient c, Account account) {
        var r = c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(r.next()).as(String.valueOf(r.json())).isEqualTo("SECOND_FACTOR");
        clock.advance(Duration.ofSeconds(30));
        r = c.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", totp(account.totpSecret())));
        assertThat(r.next()).as(String.valueOf(r.json())).isEqualTo("DONE");
    }

    String totp(byte[] secret) {
        return Totp.code(secret, Totp.step(clock.instant()));
    }
}
