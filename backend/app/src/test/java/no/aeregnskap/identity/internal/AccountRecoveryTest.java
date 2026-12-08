package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.apache.commons.codec.binary.Base32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.ImmutableCredentialRecord;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCose;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import no.aeregnskap.identity.CurrentUser;

/** Gjenoppretting når alt er mistet: lenke og kode trengs sammen, ventetiden holder, og eieren kan alltid stoppe. */
class AccountRecoveryTest extends BusinessTestSupport {

    private static final String NEW_PASSWORD = "et-helt-nytt-og-langt-passord";

    @Autowired
    AccountRecoveries recoveries;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    UserCredentialRepository credentials;
    @Autowired
    PublicKeyCredentialUserEntityRepository entities;
    @Autowired
    Passkeys passkeys;
    @Autowired
    UserAccounts accounts;
    @Autowired
    SessionRepository<? extends Session> sessionRepository;

    @BeforeEach
    @AfterEach
    void clean() {
        mail.failing = false;
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        // Andre testers saker skal ikke påvirkes når klokken spoles fram her
        jdbc.sql("""
            UPDATE account_recoveries SET status = 'STOPPED', stopped_by = 'OPERATOR', finished_at = now(), code_hash = NULL,
                new_password_hash = NULL WHERE status IN ('REQUESTED', 'WAITING', 'READY')""").update();
    }

    @Test
    void lenkeOgKodeGirNyInnloggingOgFjernerAltGammelt() throws SQLException {
        Owner owner = approvedOwner();
        String email = owner.account().email();
        Ready r = ready(owner);

        ApiClient fresh = client();
        assertThat(fresh.post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code().toLowerCase())).next())
            .isEqualTo("RECOVERY_SETUP");
        // Trinnet gir ikke tilgang til noe annet enn nytt oppsett
        assertThat(fresh.get("/api/v1/company").status()).isEqualTo(403);
        assertThat(fresh.get("/api/v1/security/sessions").status()).isEqualTo(403);
        assertThat(fresh.post("/api/v1/security/totp/setup").status()).isEqualTo(403);
        assertThat(fresh.post("/api/v1/security/setup/complete").status()).isEqualTo(403);
        assertThat(fresh.post("/api/v1/auth/recovery/setup/finish").status()).isEqualTo(400);
        // Alt gammelt virker fram til det nye er på plass
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(200);

        byte[] secret = new Base32().decode(fresh.post("/api/v1/auth/recovery/setup/totp").json().get("secret").asString());
        assertThat(fresh.post("/api/v1/auth/recovery/setup/totp/confirm", Map.of("code", totp(secret))).code()).isEqualTo("PASSWORD_REQUIRED");
        assertThat(fresh.post("/api/v1/auth/recovery/setup/password", Map.of("password", "kort")).status()).isEqualTo(400);
        assertThat(fresh.post("/api/v1/auth/recovery/setup/password", Map.of("password", NEW_PASSWORD)).status()).isEqualTo(204);
        var done = fresh.post("/api/v1/auth/recovery/setup/totp/confirm", Map.of("code", totp(secret)));
        assertThat(done.next()).isEqualTo("DONE");
        assertThat(done.json().get("recoveryCodes").size()).isEqualTo(10);

        assertThat(fresh.get("/api/v1/company").json().get("orgNumber").asString()).isEqualTo(owner.orgNumber());
        assertThat(owner.api().get("/api/v1/company").status()).as("gamle økter er logget ut").isEqualTo(401);
        assertThat(client().post("/api/v1/auth/login", Map.of("email", email, "password", PASSWORD)).status()).isEqualTo(401);
        // Nytt passord virker, men bare sammen med ny kodeapp eller nye koder
        ApiClient again = client();
        assertThat(again.post("/api/v1/auth/login", Map.of("email", email, "password", NEW_PASSWORD)).next()).isEqualTo("SECOND_FACTOR");
        clock.advance(Duration.ofSeconds(30));
        assertThat(again.post("/api/v1/auth/login/second-factor",
            Map.of("method", "RECOVERY_CODE", "code", owner.account().recoveryCodes().getFirst())).status()).isEqualTo(401);
        assertThat(again.post("/api/v1/auth/login/second-factor",
            Map.of("method", "TOTP", "code", totp(owner.account().totpSecret()))).status()).isEqualTo(401);
        assertThat(again.post("/api/v1/auth/login/second-factor",
            Map.of("method", "RECOVERY_CODE", "code", done.json().get("recoveryCodes").get(0).asString())).next()).isEqualTo("DONE");
        assertThat(mail.to(email)).anyMatch(m -> m.subject().equals("Innloggingen din er endret"));
        // Lenken virker bare én gang
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code())).code()).isEqualTo("RECOVERY_INVALID");
        assertThat(client().post("/api/v1/auth/recovery/stop", Map.of("token", r.link())).status()).isEqualTo(409);
    }

    @Test
    void svaretErLiktEntenKontoenFinnesEllerIkke() throws SQLException {
        Owner owner = approvedOwner();
        var known = client().post("/api/v1/auth/recovery/request", Map.of("email", owner.account().email().toUpperCase()));
        var unknown = client().post("/api/v1/auth/recovery/request", Map.of("email", uniqueEmail()));
        var empty = client().post("/api/v1/auth/recovery/request", Map.of());
        var repeated = client().post("/api/v1/auth/recovery/request", Map.of("email", owner.account().email()));
        assertThat(java.util.List.of(known.status(), unknown.status(), empty.status(), repeated.status())).containsOnly(202);
        assertThat(known.json()).isNull();
        assertThat(unknown.json()).isNull();
        assertThat(count(owner)).isEqualTo(1);
        // Ingen e-post før drift har bekreftet, så ingen kan bruke skjemaet til å mase på andre
        assertThat(mail.to(owner.account().email())).noneMatch(m -> m.subject().contains("innlogging"));
    }

    @Test
    void maksTreForespørslerPerDøgnOgFemFraSammeNettPerTime() throws SQLException {
        Owner owner = approvedOwner();
        UUID operator = createOperator();
        for (int i = 0; i < 5; i++) {
            request(owner);
            openId(owner).ifPresent(id -> recoveries.stopByOperator(operator, id, "10.0.0.1"));
        }
        assertThat(count(owner)).isEqualTo(3);

        ApiClient same = client();
        int last = 0;
        for (int i = 0; i < 30 && last != 429; i++) {
            last = same.post("/api/v1/auth/recovery/request", Map.of("email", uniqueEmail())).status();
        }
        assertThat(last).isEqualTo(429);
    }

    @Test
    void driftskontoOgSperretKontoKanIkkeGjenopprettes() throws SQLException {
        UUID operator = createOperator();
        String operatorEmail = accounts.findById(operator).orElseThrow().email();
        recoveries.request(operatorEmail, "10.0.0.1");
        assertThat(jdbc.sql("SELECT count(*) FROM account_recoveries WHERE user_id = ?").param(operator).query(Long.class).single()).isZero();

        Owner owner = approvedOwner();
        Ready r = ready(owner);
        jdbc.sql("UPDATE users SET status = 'DISABLED' WHERE id = ?").param(userId(owner)).update();
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code())).code()).isEqualTo("RECOVERY_INVALID");
    }

    @Test
    void ventetidenPåEtDøgnKanIkkeOmgås() throws SQLException {
        Owner owner = approvedOwner();
        UUID operator = createOperator();
        UUID id = request(owner);
        var confirmed = recoveries.confirm(operator, id, "10.0.0.1");
        String status = token(owner, "status");

        clock.advance(Duration.ofHours(24).minusMinutes(1));
        recoveries.runJob();
        assertThat(mail.to(owner.account().email())).noneMatch(m -> m.subject().equals("Nå kan du lage ny innlogging"));
        assertThat(client().post("/api/v1/auth/recovery/status", Map.of("token", status)).json().get("state").asString()).isEqualTo("WAITING");
        // Statuslenken og riktig kode er ikke nok, verken før eller etter ventetiden
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", status, "code", confirmed.code())).code()).isEqualTo("RECOVERY_INVALID");
        clock.advance(Duration.ofMinutes(2));
        recoveries.runJob();
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", status, "code", confirmed.code())).code()).isEqualTo("RECOVERY_INVALID");
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", token(owner, "ny-innlogging"), "code", confirmed.code())).next())
            .isEqualTo("RECOVERY_SETUP");
        // Databasen nekter en kortere ventetid, uansett hva appen gjør
        assertThatThrownBy(() -> jdbc.sql("UPDATE account_recoveries SET ready_at = confirmed_at + interval '1 hour' WHERE id = ?").param(id).update())
            .hasMessageContaining("account_recoveries_wait");
    }

    @Test
    void femFeilKoderStopperGjenopprettingen() throws SQLException {
        Owner owner = approvedOwner();
        Ready r = ready(owner);
        for (int left = 4; left >= 1; left--) {
            // Ny «nettleser» og IP hver gang: grensen gjelder saken, ikke den som prøver
            var wrong = client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", "AAAA-AAAA"));
            assertThat(wrong.code()).isEqualTo("INVALID_CODE");
            assertThat(wrong.json().get("message").asString()).contains(left + " forsøk igjen");
        }
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", "AAAA-AAAA")).code()).isEqualTo("RECOVERY_STOPPED");
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code())).code()).isEqualTo("RECOVERY_INVALID");
        loginWith(client(), owner.account());
    }

    @Test
    void lenkenUtløperEtterEtDøgn() throws SQLException {
        Owner owner = approvedOwner();
        Ready r = ready(owner);
        clock.advance(Duration.ofHours(24).plusSeconds(1));
        assertThat(client().post("/api/v1/auth/recovery/status", Map.of("token", r.link())).json().get("state").asString()).isEqualTo("EXPIRED");
        assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code())).code()).isEqualTo("RECOVERY_INVALID");
        clock.advance(Duration.ofMinutes(31));
        recoveries.runJob();
        assertThat(jdbc.sql("SELECT status FROM account_recoveries WHERE user_id = ?").param(userId(owner)).query(String.class).single()).isEqualTo("EXPIRED");
    }

    @Test
    void eierenKanStoppeMidtIOppsettetOgIngenNyPasskeyBlirLiggende() throws SQLException {
        Owner owner = approvedOwner();
        UUID userId = userId(owner);
        Ready r = ready(owner);
        ApiClient intruder = client();
        intruder.post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code()));
        assertThat(intruder.post("/api/v1/auth/recovery/setup/password", Map.of("password", NEW_PASSWORD)).status()).isEqualTo(204);

        assertThat(client().post("/api/v1/auth/recovery/stop", Map.of("token", token(owner, "stopp"))).status()).isEqualTo(204);

        assertThatThrownBy(() -> registerPasskeyDuringRecovery(userId)).isInstanceOf(AccessDeniedException.class);
        assertThat(passkeys.count(userId)).isZero();
        byte[] secret = new Base32().decode(intruder.post("/api/v1/auth/recovery/setup/totp").json().get("secret").asString());
        assertThat(intruder.post("/api/v1/auth/recovery/setup/totp/confirm", Map.of("code", totp(secret))).code()).isEqualTo("RECOVERY_INVALID");
        assertThat(intruder.post("/api/v1/auth/recovery/setup/finish").status()).isEqualTo(400);
        loginWith(client(), owner.account());
    }

    @Test
    void nyPasskeyErstatterAltGammeltIÉnOperasjon() throws SQLException {
        Owner owner = approvedOwner();
        UUID userId = userId(owner);
        credentials.save(passkey(userId, "Gammel"));
        Ready r = ready(owner);
        ApiClient fresh = client();
        fresh.post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code()));
        // Uten nytt passord avvises passkeyen, og den gamle står urørt
        assertThatThrownBy(() -> registerPasskeyDuringRecovery(userId)).isInstanceOf(AccessDeniedException.class);
        assertThat(passkeys.list(userId)).extracting(Passkeys.Passkey::label).containsExactly("Gammel");

        fresh.post("/api/v1/auth/recovery/setup/password", Map.of("password", NEW_PASSWORD));
        registerPasskeyDuringRecovery(userId);
        assertThat(passkeys.list(userId)).extracting(Passkeys.Passkey::label).containsExactly("Ny");
        assertThat(jdbc.sql("SELECT (SELECT count(*) FROM totp_secrets WHERE user_id = :u) + (SELECT count(*) FROM recovery_codes WHERE user_id = :u)")
            .param("u", userId).query(Long.class).single()).isZero();
        assertThat(owner.api().get("/api/v1/company").status()).isEqualTo(401);
    }

    @Test
    void utenVarselTilEierenStarterIkkeVentetiden() throws SQLException {
        Owner owner = approvedOwner();
        UUID operator = createOperator();
        UUID id = request(owner);
        mail.failing = true;
        assertThatThrownBy(() -> recoveries.confirm(operator, id, "10.0.0.1"))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code).isEqualTo("MAIL_FAILED"));
        assertThat(status(id)).isEqualTo("REQUESTED");
        mail.failing = false;
        recoveries.confirm(operator, id, "10.0.0.1");
        clock.advance(Duration.ofHours(25));
        mail.failing = true;
        recoveries.runJob();
        assertThat(status(id)).as("prøves på nytt").isEqualTo("WAITING");
        mail.failing = false;
        recoveries.runJob();
        assertThat(status(id)).isEqualTo("READY");
    }

    @Test
    void bareDriftMedFerskPasskeyKanBekrefte() throws SQLException {
        Owner owner = approvedOwner();
        UUID id = request(owner);
        String confirm = "/api/v1/operations/recoveries/" + id + "/confirm";
        String stop = "/api/v1/operations/recoveries/" + id + "/stop";
        for (String path : new String[] {confirm, stop}) {
            assertThat(client().post(path).status()).isIn(401, 403);
            assertThat(owner.api().post(path).status()).isEqualTo(403);
        }
        UUID operator = createOperator();
        assertThat(operatorClient(operator, "PASSWORD", clock.instant()).post(confirm).status()).isEqualTo(403);
        assertThat(operatorClient(operator, "PASSKEY", clock.instant().minus(Duration.ofMinutes(6))).post(confirm).code()).isEqualTo("STEP_UP_REQUIRED");
        ApiClient drift = operatorClient(operator, "PASSKEY", clock.instant());
        ApiClient noCsrf = operatorClient(operator, "PASSKEY", clock.instant());
        noCsrf.sendCsrf = false;
        assertThat(noCsrf.post(confirm).status()).isEqualTo(403);
        assertThat(status(id)).isEqualTo("REQUESTED");

        var ok = drift.post(confirm);
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.json().get("code").asString()).matches("[A-Z2-9]{4}-[A-Z2-9]{4}");
        assertThat(drift.post(confirm).status()).as("koden kan ikke hentes på nytt").isEqualTo(409);

        // Drift har koden, men aldri lenken: ikke i oversikten og ikke i loggen
        var dashboard = String.valueOf(drift.get("/api/v1/operations").json());
        assertThat(dashboard).contains(id.toString(), "RECOVERY_CONFIRMED")
            .doesNotContain(owner.account().email(), token(owner, "status"), ok.json().get("code").asString());
        assertThat(mail.to(owner.account().email())).noneMatch(m -> m.text().contains(ok.json().get("code").asString()));
        try (var c = operationsConnection(); var st = c.createStatement()) {
            for (String sql : new String[] {"SELECT * FROM account_recoveries", "UPDATE account_recoveries SET status = 'READY'"}) {
                assertThatThrownBy(() -> st.execute(sql)).isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
            }
        }
    }

    @Test
    void hemmeligheteneStårIkkeIKlartekstIDatabasen() throws SQLException {
        Owner owner = approvedOwner();
        Ready r = ready(owner);
        String row = jdbc.sql("SELECT row_to_json(r)::text FROM account_recoveries r WHERE user_id = ?").param(userId(owner)).query(String.class).single();
        String log = jdbc.sql("SELECT string_agg(details::text, ' ') FROM audit_log WHERE event_type LIKE 'RECOVERY%'").query(String.class).single();
        assertThat(row + log).doesNotContain(r.link(), r.code(), r.code().replace("-", ""));
    }

    @Test
    void bryterenStengerHeleFunksjonen() throws SQLException {
        Owner owner = approvedOwner();
        Ready r = ready(owner);
        setFlag("gjenoppretting", "OFF");
        try {
            assertThat(client().post("/api/v1/auth/recovery/request", Map.of("email", uniqueEmail())).status()).isEqualTo(503);
            assertThat(client().post("/api/v1/auth/recovery/redeem", Map.of("token", r.link(), "code", r.code())).status()).isEqualTo(503);
            // Å stoppe skal alltid gå
            assertThat(client().post("/api/v1/auth/recovery/stop", Map.of("token", r.link())).status()).isEqualTo(204);
        } finally {
            setFlag("gjenoppretting", "ALL");
        }
    }

    /* ---------- Hjelpere ---------- */

    private record Ready(String link, String code) {
    }

    private Ready ready(Owner owner) throws SQLException {
        UUID id = request(owner);
        var confirmed = recoveries.confirm(createOperator(), id, "10.0.0.1");
        clock.advance(Duration.ofHours(24).plusSeconds(1));
        // Den gamle økten er utløpt. Eieren logger inn på nytt, så testene kan vise at også den blir logget ut
        owner.api().get("/api/v1/auth/status");
        loginWith(owner.api(), owner.account());
        recoveries.runJob();
        return new Ready(token(owner, "ny-innlogging"), confirmed.code());
    }

    private UUID request(Owner owner) {
        recoveries.request(owner.account().email(), "10.0.0.1");
        return openId(owner).orElse(null);
    }

    private java.util.Optional<UUID> openId(Owner owner) {
        return jdbc.sql("SELECT id FROM account_recoveries WHERE user_id = ? AND status = 'REQUESTED'").param(userId(owner)).query(UUID.class).optional();
    }

    private long count(Owner owner) {
        return jdbc.sql("SELECT count(*) FROM account_recoveries WHERE user_id = ?").param(userId(owner)).query(Long.class).single();
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM account_recoveries WHERE id = ?").param(id).query(String.class).single();
    }

    private UUID userId(Owner owner) {
        return accounts.findByEmail(owner.account().email()).orElseThrow().id();
    }

    private String token(Owner owner, String page) {
        var pattern = Pattern.compile("https://\\S+/kom-inn-igjen/" + page + "#([A-Za-z0-9_-]{43})");
        return mail.to(owner.account().email()).reversed().stream().map(m -> pattern.matcher(m.text())).filter(java.util.regex.Matcher::find)
            .findFirst().orElseThrow().group(1);
    }

    /** En innlogget driftsøkt, laget rett i øktlageret siden passkey krever en ekte nettleser. */
    private ApiClient operatorClient(UUID operator, String method, Instant stepUpAt) {
        return operatorClient(sessionRepository, operator, method, stepUpAt);
    }

    private <S extends Session> ApiClient operatorClient(SessionRepository<S> repository, UUID operator, String method, Instant stepUpAt) {
        S session = repository.createSession();
        CurrentUser user = accounts.findById(operator).orElseThrow().toCurrentUser();
        session.setAttribute("SPRING_SECURITY_CONTEXT", new SecurityContextImpl(new AppAuthentication(user, AuthStage.FULL)));
        session.setAttribute("regnskap.userId", operator);
        session.setAttribute(AuthSessions.ATTR_LOGIN_METHOD, method);
        session.setAttribute(AuthSessions.ATTR_LOGIN_AT, clock.instant());
        session.setAttribute(AuthSessions.ATTR_LAST_ACTIVITY, clock.instant());
        session.setAttribute(AuthSessions.ATTR_STEP_UP_AT, stepUpAt);
        repository.save(session);
        ApiClient c = client();
        c.setCookie("regnskap_session", Base64.getEncoder().encodeToString(session.getId().getBytes(StandardCharsets.UTF_8)));
        return c;
    }

    /** Det Spring Security gjør når nettleseren har laget en passkey. Ekte passkey prøves i nettlesertesten. */
    private void registerPasskeyDuringRecovery(UUID userId) {
        var user = accounts.findById(userId).orElseThrow().toCurrentUser();
        SecurityContextHolder.getContext().setAuthentication(new AppAuthentication(user, AuthStage.RECOVERY));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try {
            credentials.save(passkey(userId, "Ny"));
        } finally {
            SecurityContextHolder.clearContext();
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private ImmutableCredentialRecord passkey(UUID userId, String label) {
        return ImmutableCredentialRecord.builder().credentialId(Bytes.random())
            .userEntityUserId(entities.findByUsername(userId.toString()).getId())
            .publicKey(new ImmutablePublicKeyCose(new byte[] {1, 2, 3})).signatureCount(0).uvInitialized(true)
            .transports(Set.of()).backupEligible(false).backupState(false).credentialType(PublicKeyCredentialType.PUBLIC_KEY)
            .created(Instant.now()).lastUsed(Instant.now()).label(label).build();
    }
}
