package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import no.aeregnskap.platform.DemoValue;

class CompanyOnboardingTest extends IdentityTestSupport {

    private static final String COMPANY = "/api/v1/company";
    private static final String ONBOARDING = COMPANY + "/onboarding";
    private static final String LOOKUP = COMPANY + "/lookup";
    private static final String ORG_A = "999000029";
    private static final String ORG_B = "999000045";

    @Autowired
    JdbcClient jdbc;

    @Autowired
    List<DemoValue> demoValues;

    @Test
    void kreverFullInnloggingForOppslagOgRegistrering() {
        ApiClient c = client();
        assertThat(c.get(ONBOARDING).status()).isEqualTo(401);
        assertThat(c.post(LOOKUP, Map.of("orgNumber", ORG_A)).status()).isEqualTo(401);

        String email = uniqueEmail();
        assertThat(c.post("/api/v1/auth/register", Map.of("fullName", "Test Testesen", "email", email,
            "password", PASSWORD)).status()).isEqualTo(202);
        assertThat(c.post("/api/v1/auth/verify-email", Map.of("code", mail.latestCode(email))).status())
            .isEqualTo(200);
        assertThat(c.get(ONBOARDING).status()).isEqualTo(403);
        assertThat(c.post(ONBOARDING, Map.of("orgNumber", ORG_A)).status()).isEqualTo(403);
    }

    @Test
    void automatiskForetaksstatusHolderIkkeOktenAapen() {
        ApiClient c = registerWithTotp().client();
        clock.advance(Duration.ofMinutes(45));
        assertThat(c.get(ONBOARDING).status()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(16));
        assertThat(c.get(ONBOARDING).code()).isEqualTo("SESSION_LOCKED");
    }

    @Test
    void godtarBareEnkFraRegisteretOgDemoBlokkererProduksjon() {
        ApiClient c = registerWithTotp().client();
        assertThat(c.post(LOOKUP, Map.of("orgNumber", "999000028")).code()).isEqualTo("INVALID_ORG_NUMBER");
        assertThat(c.post(LOOKUP, Map.of("orgNumber", "999000010")).status()).isEqualTo(404);
        assertThat(c.post(LOOKUP, Map.of("orgNumber", "999000053")).code()).isEqualTo("COMPANY_NOT_ENK");
        assertThat(c.post(ONBOARDING, Map.of("orgNumber", "999000053", "legalForm", "ENK")).status())
            .isEqualTo(400);
        assertThat(c.get(ONBOARDING).json().get("status").asString()).isEqualTo("MISSING");
        assertThat(demoValues).anyMatch(value -> value.name().equals("ENTITY_REGISTER") && value.active());
        assertThat(demoValues).anyMatch(value -> value.name().equals("DEMO_PAGES") && value.active());
    }

    @Test
    void egetForetakUtledesFraSesjonenOgMaaGodkjennes() throws SQLException {
        Account first = registerWithTotp();
        Account second = registerWithTotp();
        ApiClient a = first.client();
        ApiClient b = second.client();

        assertThat(a.get(COMPANY).code()).isEqualTo("COMPANY_NOT_APPROVED");
        assertThat(a.post(ONBOARDING, Map.of("orgNumber", "999 000 029", "name", "Klientens navn",
            "approvalStatus", "APPROVED")).status()).isEqualTo(201);

        var duplicate = b.post(ONBOARDING, Map.of("orgNumber", ORG_A));
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(b.get(ONBOARDING).json().get("status").asString()).isEqualTo("MISSING");
        assertThat(b.get(COMPANY + "?orgNumber=" + ORG_A).status()).isEqualTo(403);

        assertThat(b.post(ONBOARDING, Map.of("orgNumber", ORG_B)).status()).isEqualTo(201);
        assertThat(a.post(ONBOARDING, Map.of("orgNumber", ORG_B)).status()).isEqualTo(409);
        assertThat(a.get(ONBOARDING).json().get("status").asString()).isEqualTo("PENDING");
        assertThat(a.get(COMPANY).status()).isEqualTo(403);
        assertThat(b.get(COMPANY).status()).isEqualTo(403);
        assertThat(a.get(COMPANY + "/features").status()).isEqualTo(403);

        UUID idA = verifyAndApprove(ORG_A, first.email(), "Eksempel ENK");
        UUID idB = verifyAndApprove(ORG_B, second.email(), "Testforetak ENK");
        assertThat(a.get(COMPANY + "?companyId=" + idB).json().get("orgNumber").asString()).isEqualTo(ORG_A);
        assertThat(b.get(COMPANY + "?companyId=" + idA).json().get("orgNumber").asString()).isEqualTo(ORG_B);
        assertThat(a.get(COMPANY + "/" + idB).status()).isEqualTo(403);
        assertThat(b.get(COMPANY).json().get("name").asString()).isEqualTo("Testforetak ENK");
        var features = a.get(COMPANY + "/features").json();
        assertThat(features.get("demoPages").asBoolean()).isTrue();
        assertThat(features.get("activity").asBoolean()).isFalse();
        assertThat(jdbc.sql("SELECT count(*) FROM companies").query(Long.class).single()).isZero();
    }

    private UUID verifyAndApprove(String orgNumber, String ownerEmail, String name) throws SQLException {
        try (var connection = ownerConnection();
             var find = connection.prepareStatement("""
                SELECT c.id, c.name, c.approval_status, c.register_data->>'source' AS source,
                  (SELECT count(*) FROM audit_log WHERE company_id = c.id AND actor_user_id = u.id
                    AND event_type = 'COMPANY_REGISTERED') AS events
                FROM companies c JOIN users u ON c.owner_user_id = u.id
                WHERE c.org_number = ? AND u.email = ? AND c.register_fetched_at IS NOT NULL
                """);
             var approve = connection.prepareStatement("UPDATE companies SET approval_status = 'APPROVED' WHERE id = ?")) {
            find.setString(1, orgNumber);
            find.setString(2, ownerEmail);
            try (var result = find.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("name")).isEqualTo(name);
                assertThat(result.getString("approval_status")).isEqualTo("PENDING");
                assertThat(result.getString("source")).isEqualTo("Demodata for Enhetsregisteret");
                assertThat(result.getLong("events")).isEqualTo(1L);
                UUID id = result.getObject("id", UUID.class);
                approve.setObject(1, id);
                assertThat(approve.executeUpdate()).isEqualTo(1);
                return id;
            }
        }
    }
}
