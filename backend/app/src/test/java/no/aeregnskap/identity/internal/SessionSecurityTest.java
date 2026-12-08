package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Låsing, gjenopprettingskoder, øktgrenser, step-up, aktive økter, nye enheter og frekvensbegrensning. */
class SessionSecurityTest extends IdentityTestSupport {

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @org.springframework.beans.factory.annotation.Autowired
    RecoveryCodes recoveryCodes;

    @Test
    void kontoenLasesEtterFemFeilOgApnesEtterFemtenMinutter() {
        Account account = registerWithTotp();
        ApiClient c = client();
        for (int i = 0; i < 5; i++) {
            assertThat(c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", "feil-passord-" + i)).status())
                .isEqualTo(401);
        }
        var locked = c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(locked.status()).isEqualTo(429);
        assertThat(locked.code()).isEqualTo("TOO_MANY_ATTEMPTS");
        assertThat(mail.to(account.email())).anyMatch(m -> m.subject().equals("Kontoen din er midlertidig låst"));

        clock.advance(Duration.ofMinutes(16));
        assertThat(c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD)).next())
            .isEqualTo("SECOND_FACTOR");
    }

    @Test
    void feilTotpTellerOgsaaMotLasing() {
        Account account = registerWithTotp();
        ApiClient c = client();
        for (int i = 0; i < 4; i++) {
            c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
            assertThat(c.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", "000000")).code())
                .isIn("INVALID_CODE");
        }
        c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(c.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", "000000")).code())
            .isEqualTo("TOO_MANY_ATTEMPTS");
        assertThat(c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD)).code())
            .isEqualTo("TOO_MANY_ATTEMPTS");
    }

    @Test
    void gjenopprettingskodeVirkerEnGang() {
        Account account = registerWithTotp();
        String code = account.recoveryCodes().get(3).toLowerCase();
        ApiClient a = client();
        a.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(a.post("/api/v1/auth/login/second-factor", Map.of("method", "RECOVERY_CODE", "code", code)).next())
            .isEqualTo("DONE");
        assertThat(a.get("/api/v1/auth/status").json().get("factors").get("recoveryCodesLeft").asInt()).isEqualTo(9);
        assertThat(mail.to(account.email())).anyMatch(m -> m.subject().equals("En gjenopprettingskode er brukt"));

        ApiClient b = client();
        b.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(b.post("/api/v1/auth/login/second-factor", Map.of("method", "RECOVERY_CODE", "code", code)).code())
            .isEqualTo("INVALID_CODE");
    }

    @Test
    void oktenUtloperEtterTjuefireTimer() {
        Account account = registerWithTotp();
        ApiClient c = login(account);
        // Holder økten aktiv (under 1 t mellom kall) til 24 t er passert.
        for (int i = 0; i < 24; i++) {
            clock.advance(Duration.ofMinutes(59));
            if (i < 23) {
                assertThat(c.get("/api/v1/security/sessions").status()).isEqualTo(200);
            }
        }
        clock.advance(Duration.ofMinutes(30));
        var r = c.get("/api/v1/security/sessions");
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.code()).isEqualTo("SESSION_EXPIRED");
        assertThat(c.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void skjermenLasesEtterEnTimeUtenAktivitetOgLasesOppMedPassord() {
        Account account = registerWithTotp();
        ApiClient c = login(account);
        clock.advance(Duration.ofMinutes(61));

        var r = c.get("/api/v1/security/sessions");
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.code()).isEqualTo("SESSION_LOCKED");
        assertThat(c.get("/api/v1/auth/status").json().get("locked").asBoolean()).isTrue();

        assertThat(c.post("/api/v1/auth/unlock", Map.of("password", "feil-passord-1")).code()).isEqualTo("INVALID_PASSWORD");
        assertThat(c.post("/api/v1/auth/unlock", Map.of("password", PASSWORD)).next()).isEqualTo("DONE");
        assertThat(c.get("/api/v1/security/sessions").status()).isEqualTo(200);
    }

    @Test
    void nyeGjenopprettingskoderKreverStepUp() {
        Account account = registerWithTotp();
        ApiClient c = login(account);
        clock.advance(Duration.ofMinutes(6));
        var r = c.post("/api/v1/security/recovery-codes");
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.code()).isEqualTo("STEP_UP_REQUIRED");

        clock.advance(Duration.ofSeconds(30));
        assertThat(c.post("/api/v1/security/step-up", Map.of("password", PASSWORD, "code", totp(account.totpSecret()))).status())
            .isEqualTo(204);
        r = c.post("/api/v1/security/recovery-codes");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.json().get("recoveryCodes")).hasSize(10);
        assertThat(c.get("/api/v1/auth/status").json().get("factors").get("recoveryCodesLeft").asInt()).isEqualTo(10);
    }

    @Test
    void aktiveOkterVisesOgAndreKanLoggesUt() {
        Account account = registerWithTotp();
        ApiClient laptop = login(account);
        ApiClient ipad = login(account);

        var sessions = laptop.get("/api/v1/security/sessions");
        assertThat(sessions.json()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(sessions.json().get(0).get("current").asBoolean()).isTrue();
        assertThat(sessions.json().toString()).doesNotContain("regnskap_session");

        assertThat(laptop.post("/api/v1/security/sessions/logout-others").json().get("count").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(ipad.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isFalse();
        assertThat(laptop.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isTrue();
    }

    @Test
    void utloggingAvslutterOkten() {
        Account account = registerWithTotp();
        ApiClient c = login(account);
        assertThat(c.post("/api/v1/auth/logout").status()).isEqualTo(204);
        assertThat(c.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isFalse();
        assertThat(c.get("/api/v1/security/sessions").status()).isEqualTo(401);
    }

    @Test
    void nyEnhetGirEpostKjentEnhetGjorIkkeDet() {
        Account account = registerWithTotp();
        long before = newDeviceMails(account);

        ApiClient fresh = login(account);
        assertThat(newDeviceMails(account)).isEqualTo(before + 1);

        fresh.post("/api/v1/auth/logout");
        loginWith(fresh, account);
        assertThat(newDeviceMails(account)).isEqualTo(before + 1);
    }

    @Test
    void forMangeForsokFraSammeIpStoppes() {
        ApiClient c = client();
        int last = 0;
        for (int i = 0; i < 25; i++) {
            last = c.post("/api/v1/auth/login", Map.of("email", uniqueEmail(), "password", "feil-passord-123")).status();
        }
        assertThat(last).isEqualTo(429);
    }

    @Test
    void passkeyKanRegistreresUnderOppsett() {
        ApiClient c = client();
        String email = uniqueEmail();
        assertThat(c.post("/webauthn/register/options").status()).isIn(400, 401, 403);

        c.post("/api/v1/auth/register", Map.of("fullName", "Pass Key", "email", email, "password", PASSWORD));
        c.post("/api/v1/auth/verify-email", Map.of("code", mail.latestCode(email)));
        var options = c.post("/webauthn/register/options");
        assertThat(options.status()).as(String.valueOf(options.json())).isEqualTo(200);
        assertThat(options.json().get("rp").get("id").asString()).isEqualTo("localhost");
        // Nøkkelringen (f.eks. Passord-appen på Mac) skal vise e-post og navn, ikke den interne bruker-id-en
        assertThat(options.json().get("user").get("name").asString()).isEqualTo(email);
        assertThat(options.json().get("user").get("displayName").asString()).isEqualTo("Pass Key");
        assertThat(options.json().get("challenge").asString()).isNotBlank();

        assertThat(c.post("/api/v1/security/setup/complete").code()).isEqualTo("NO_PASSKEY");
    }

    @Test
    void passkeyKreverStepUpNarManErFulltInnlogget() {
        Account account = registerWithTotp();
        ApiClient c = login(account);
        clock.advance(Duration.ofMinutes(6));
        assertThat(c.post("/webauthn/register", Map.of()).status()).isEqualTo(403);
    }

    @Test
    void passkeyInnloggingsvalgErApne() {
        var r = client().post("/webauthn/authenticate/options");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.json().get("challenge").asString()).isNotBlank();
        assertThat(r.json().get("rpId").asString()).isEqualTo("localhost");
    }

    @Test
    void avbruttBytteAvKodeappFjernerIkkeAndreFaktor() {
        Account account = registerWithTotp();
        ApiClient c = login(account);
        assertThat(c.post("/api/v1/security/totp/setup").status()).isEqualTo(200);

        // Byttet ble aldri bekreftet: passord alene gir fortsatt ikke tilgang, og den gamle appen virker
        login(account);

        var setup = c.post("/api/v1/security/totp/setup");
        byte[] replacement = new org.apache.commons.codec.binary.Base32().decode(setup.json().get("secret").asString());
        assertThat(c.post("/api/v1/security/totp/confirm", Map.of("code", totp(replacement))).status()).isEqualTo(200);
        assertThat(mail.to(account.email())).anyMatch(m -> m.subject().equals("Autentiseringsappen er byttet"));

        clock.advance(Duration.ofSeconds(30));
        ApiClient old = client();
        old.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(old.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", totp(account.totpSecret()))).code())
            .isEqualTo("INVALID_CODE");
        assertThat(old.post("/api/v1/auth/login/second-factor", Map.of("method", "TOTP", "code", totp(replacement))).next())
            .isEqualTo("DONE");
    }

    @Test
    void sikretKontoUtenFaktorKreverGjenopprettingskode() {
        Account account = registerWithTotp();
        jdbc.sql("DELETE FROM totp_secrets WHERE user_id = (SELECT id FROM users WHERE email = ?)").param(account.email()).update();
        var r = client().post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(r.next()).isEqualTo("SECOND_FACTOR");
        assertThat(r.json().get("methods").toString()).isEqualTo("[\"RECOVERY_CODE\"]");
    }

    @Test
    void passordKanByttesOgAndreEnheterLoggesUt() {
        Account account = registerWithTotp();
        ApiClient other = login(account);
        ApiClient c = login(account);
        String next = "et-helt-nytt-og-langt-passord";

        clock.advance(Duration.ofMinutes(6));
        assertThat(c.post("/api/v1/security/password", Map.of("newPassword", next)).code()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(c.post("/api/v1/security/step-up", Map.of("password", PASSWORD, "code", totp(account.totpSecret()))).status())
            .isEqualTo(204);
        assertThat(c.post("/api/v1/security/password", Map.of("newPassword", "kort")).code()).isEqualTo("PASSWORD_TOO_SHORT");
        assertThat(c.post("/api/v1/security/password", Map.of("newPassword", PASSWORD)).code()).isEqualTo("PASSWORD_UNCHANGED");
        assertThat(c.post("/api/v1/security/password", Map.of("newPassword", next)).status()).isEqualTo(204);

        assertThat(c.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isTrue();
        assertThat(other.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isFalse();
        assertThat(mail.to(account.email())).anyMatch(m -> m.subject().equals("Passordet ditt er byttet"));
        assertThat(client().post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD)).status()).isEqualTo(401);
        assertThat(client().post("/api/v1/auth/login", Map.of("email", account.email(), "password", next)).next())
            .isEqualTo("SECOND_FACTOR");
    }

    @Test
    void passordbytteKreverInnlogging() {
        assertThat(client().post("/api/v1/security/password", Map.of("newPassword", "et-helt-nytt-og-langt-passord")).status())
            .isIn(401, 403);
        Account account = registerWithTotp();
        ApiClient halfway = client();
        halfway.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(halfway.post("/api/v1/security/password", Map.of("newPassword", "et-helt-nytt-og-langt-passord")).status())
            .isEqualTo(403);
    }

    @Test
    void gammelPassordhashOppgraderesVedInnlogging() {
        Account account = registerWithTotp();
        assertThat(passwordHash(account)).startsWith("{pbkdf2-600k}");
        String old = "{pbkdf2}" + org.springframework.security.crypto.password.Pbkdf2PasswordEncoder
            .defaultsForSpringSecurity_v5_8().encode(PASSWORD);
        jdbc.sql("UPDATE users SET password_hash = ? WHERE email = ?").params(old, account.email()).update();

        client().post("/api/v1/auth/login", Map.of("email", account.email(), "password", "feil-passord-123"));
        assertThat(passwordHash(account)).isEqualTo(old);
        login(account);
        assertThat(passwordHash(account)).startsWith("{pbkdf2-600k}");
        login(account);
    }

    @Test
    void gamleGjenopprettingskoderBeskyttesOgVirkerFortsatt() {
        Account account = registerWithTotp();
        String hashes = "SELECT code_hash FROM recovery_codes WHERE user_id = (SELECT id FROM users WHERE email = ?)";
        assertThat(jdbc.sql(hashes).param(account.email()).query(String.class).list()).hasSize(10).allMatch(h -> h.startsWith("v2:"));

        jdbc.sql("DELETE FROM recovery_codes WHERE user_id = (SELECT id FROM users WHERE email = ?)").param(account.email()).update();
        jdbc.sql("INSERT INTO recovery_codes (user_id, code_hash) SELECT id, ? FROM users WHERE email = ?")
            .params(Crypto.sha256Hex("recovery:ABCDE23456"), account.email()).update();
        recoveryCodes.protectOldCodes();
        recoveryCodes.protectOldCodes(); // tåler å kjøres flere ganger
        assertThat(jdbc.sql(hashes).param(account.email()).query(String.class).single()).startsWith("v2:");

        ApiClient c = client();
        c.post("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD));
        assertThat(c.post("/api/v1/auth/login/second-factor", Map.of("method", "RECOVERY_CODE", "code", "abcde-23456")).next())
            .isEqualTo("DONE");
    }

    @Test
    void ukjentEpostLasesLiktSomEnEkteKonto() {
        Account account = registerWithTotp();
        String unknown = uniqueEmail();
        for (int i = 0; i < 6; i++) {
            var real = client().post("/api/v1/auth/login", Map.of("email", account.email(), "password", "feil-passord-123"));
            var none = client().post("/api/v1/auth/login", Map.of("email", unknown, "password", "feil-passord-123"));
            assertThat(none.status()).isEqualTo(real.status());
            assertThat(none.json()).isEqualTo(real.json());
        }
    }

    @Test
    void frekvensgrensenGjelderHeleIpv6Nettet() {
        assertThat(RateLimitFilter.network("2001:db8:1:2::1")).isEqualTo(RateLimitFilter.network("2001:db8:1:2:ffff::9"))
            .isNotEqualTo(RateLimitFilter.network("2001:db8:1:3::1"));
        assertThat(RateLimitFilter.network("192.0.2.1")).isEqualTo("192.0.2.1");
    }

    @Test
    void passkeyKanFjernesMenIkkeDenSisteInnloggingsmaaten() {
        Account account = registerWithTotp();
        Account stranger = registerWithTotp();
        addPasskey(account, "Mac");
        addPasskey(account, "iPhone");
        ApiClient lost = login(account);
        ApiClient c = login(account);
        var list = c.get("/api/v1/security/passkeys").json();
        assertThat(list).hasSize(2);
        String first = list.get(0).get("id").asString();
        String second = list.get(1).get("id").asString();

        // En annen bruker ser den ikke og kan ikke fjerne den
        ApiClient other = login(stranger);
        assertThat(other.get("/api/v1/security/passkeys").json()).isEmpty();
        assertThat(other.post("/api/v1/security/passkeys/" + first + "/remove").status()).isEqualTo(404);

        clock.advance(Duration.ofMinutes(6));
        assertThat(c.post("/api/v1/security/passkeys/" + first + "/remove").code()).isEqualTo("STEP_UP_REQUIRED");
        c.post("/api/v1/security/step-up", Map.of("password", PASSWORD, "code", totp(account.totpSecret())));
        assertThat(c.post("/api/v1/security/passkeys/" + first + "/remove").status()).isEqualTo(204);
        assertThat(lost.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isFalse();
        assertThat(c.get("/api/v1/auth/status").json().get("authenticated").asBoolean()).isTrue();
        assertThat(mail.to(account.email())).anyMatch(m -> m.subject().equals("En passkey er fjernet"));

        // Uten kodeapp er den siste passkeyen eneste vei inn, og blir stående
        jdbc.sql("DELETE FROM totp_secrets WHERE user_id = (SELECT id FROM users WHERE email = ?)").param(account.email()).update();
        assertThat(c.post("/api/v1/security/passkeys/" + second + "/remove").code()).isEqualTo("LAST_FACTOR");
        assertThat(c.get("/api/v1/security/passkeys").json()).hasSize(1);
    }

    private void addPasskey(Account account, String label) {
        jdbc.sql("""
                INSERT INTO user_credentials (credential_id, user_entity_user_id, public_key, signature_count, uv_initialized,
                    backup_eligible, authenticator_transports, public_key_credential_type, backup_state, created, last_used, label)
                SELECT ?, e.id, ?, 0, true, false, 'internal', 'public-key', false, now(), now(), ?
                FROM user_entities e JOIN users u ON e.name = u.id::text WHERE u.email = ?""")
            .params(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(Crypto.randomBytes(32)),
                new byte[] {1, 2, 3}, label, account.email()).update();
    }

    private String passwordHash(Account account) {
        return jdbc.sql("SELECT password_hash FROM users WHERE email = ?").param(account.email()).query(String.class).single();
    }

    private long newDeviceMails(Account account) {
        return mail.to(account.email()).stream().filter(m -> m.subject().equals("Ny innlogging i AE Regnskap")).count();
    }
}
