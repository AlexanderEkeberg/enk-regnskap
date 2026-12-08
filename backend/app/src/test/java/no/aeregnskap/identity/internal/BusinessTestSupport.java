package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.annotation.Autowired;

import no.aeregnskap.platform.FeatureService;

/** Felles for tester av forretningsdata (fase B): innlogget bruker med godkjent foretak. */
abstract class BusinessTestSupport extends IdentityTestSupport {

    private static final AtomicInteger NEXT_ORG = new AtomicInteger();

    @Autowired
    FeatureService features;

    record Owner(Account account, UUID companyId, String orgNumber) {
        ApiClient api() {
            return account.client();
        }
    }

    /**
     * Registrerer, setter opp TOTP, søker om et demo-ENK og godkjenner det direkte i databasen.
     * Foretaket er MVA-registrert og har fakturaoppsett (adresse og kontonummer), så det kan fakturere med MVA.
     */
    Owner approvedOwner() throws SQLException {
        Owner owner = approvedOwnerWithoutInvoiceSetup();
        try (var c = ownerConnection(); var ps = c.prepareStatement("""
                UPDATE companies SET vat_registered = true WHERE id = ?;
                INSERT INTO company_invoice_settings (company_id, address_line, postal_code, city, bank_account, email)
                VALUES (?, 'Storgata 1', '1440', 'Drøbak', '12345678903', 'post@foretak.no')""")) {
            ps.setObject(1, owner.companyId());
            ps.setObject(2, owner.companyId());
            ps.execute();
        }
        return owner;
    }

    /** Godkjent foretak slik det kommer fra registeret: ikke MVA-registrert og uten fakturaoppsett. */
    Owner approvedOwnerWithoutInvoiceSetup() throws SQLException {
        Account account = registerWithTotp();
        String org = demoOrgNumber();
        var result = account.client().post("/api/v1/company/onboarding", Map.of("orgNumber", org));
        assertThat(result.status()).as("Registrering av testforetak %s: %s", org, result.code()).isEqualTo(201);
        try (var c = ownerConnection();
             var ps = c.prepareStatement("UPDATE companies SET approval_status = 'APPROVED' WHERE org_number = ? RETURNING id")) {
            ps.setString(1, org);
            try (var rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return new Owner(account, rs.getObject(1, UUID.class), org);
            }
        }
    }

    static UUID createOperator() throws SQLException {
        UUID id = UUID.randomUUID();
        try (var c = ownerConnection(); var ps = c.prepareStatement(
                "INSERT INTO users (id, email, full_name, role) VALUES (?, ?, 'Drift', 'OPERATOR')")) {
            ps.setObject(1, id);
            ps.setString(2, id + "@drift.test");
            ps.executeUpdate();
        }
        return id;
    }

    void setFlag(String key, String state) throws SQLException {
        try (var c = ownerConnection(); var ps = c.prepareStatement("UPDATE feature_flags SET state = ? WHERE key = ?")) {
            ps.setString(1, state);
            ps.setString(2, key);
            assertThat(ps.executeUpdate()).isEqualTo(1);
        }
        features.invalidate();
    }

    /** Gyldig org.nr. i demoregisterets 998-serie (alltid ENK) */
    static String demoOrgNumber() {
        int[] w = {3, 2, 7, 6, 5, 4, 3, 2};
        while (true) {
            String n = "998" + String.format("%05d", NEXT_ORG.getAndIncrement());
            int sum = 0;
            for (int i = 0; i < 8; i++) {
                sum += (n.charAt(i) - '0') * w[i];
            }
            int check = (11 - sum % 11) % 11;
            if (check < 10) {
                return n + check;
            }
        }
    }

    /** Teller rader som appens databasebruker ser når foretaket er satt til {@code companyId} (RLS). */
    long countAs(UUID companyId, String table, UUID rowId) throws SQLException {
        try (var c = appConnection()) {
            c.setAutoCommit(false);
            try (var set = c.prepareStatement("SELECT set_config('app.company_id', ?, true)")) {
                set.setString(1, companyId.toString());
                set.execute();
            }
            try (var ps = c.prepareStatement("SELECT count(*) FROM " + table + " WHERE id = ?")) {
                ps.setObject(1, rowId);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            } finally {
                c.rollback();
            }
        }
    }
}
