package no.aeregnskap.invoicing;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import no.aeregnskap.company.CompanyProfiles;

/** Selgeren (innlogget brukers foretak) slik den skal stå på en ny faktura. Kalles med foretaket satt (RLS). */
@Component
class Sellers {

    record Seller(String name, String orgNumber, boolean vatRegistered, String address, String bankAccount, String email,
                  String phone, String addressLine, String postalCode, String city, boolean businessRegistered,
                  java.util.UUID logoDocumentId, String accentColor, java.util.UUID letterheadDocumentId, InvoiceLayout layout,
                  String swift, String ourReference) {

        /** Verdiene til {@link Invoices#SELLER_COLUMNS}, i samme rekkefølge */
        java.util.List<Object> columnValues() {
            var values = new java.util.ArrayList<Object>(java.util.Arrays.asList(name, orgNumber, vatRegistered, address,
                bankAccount, email, phone, addressLine, postalCode, city, businessRegistered, logoDocumentId, accentColor,
                layout.template() == InvoiceLayout.Template.LETTERHEAD ? letterheadDocumentId : null));
            values.addAll(layout.columns());
            values.add(swift);
            values.add(ourReference);
            return values;
        }
    }

    private final JdbcClient jdbc;
    private final CompanyProfiles profiles;

    Sellers(JdbcClient jdbc, CompanyProfiles profiles) {
        this.jdbc = jdbc;
        this.profiles = profiles;
    }

    Optional<Seller> current() {
        var profile = profiles.current();
        return jdbc.sql("SELECT * FROM company_invoice_settings WHERE company_id = current_company_id()")
            .query((rs, n) -> new Seller(profile.name(), profile.orgNumber(), profile.vatRegistered(),
                rs.getString("address_line") + ", " + rs.getString("postal_code") + " " + rs.getString("city"),
                rs.getString("bank_account"), rs.getString("email"), rs.getString("phone"),
                rs.getString("address_line"), rs.getString("postal_code"), rs.getString("city"), profile.businessRegistered(),
                rs.getObject("logo_document_id", java.util.UUID.class), rs.getString("accent_color"),
                rs.getObject("letterhead_document_id", java.util.UUID.class), InvoiceLayout.read(rs, ""),
                rs.getString("swift"), rs.getString("our_reference"))).optional();
    }

    boolean vatRegistered() {
        return profiles.current().vatRegistered();
    }

    Seller require() {
        return current().orElseThrow(() -> no.aeregnskap.platform.web.ApiProblem.invalid("INVOICE_SETTINGS_MISSING",
            "Fyll inn adresse og kontonummer under Innstillinger → Faktura før du utsteder fakturaer."));
    }
}
