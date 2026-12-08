package no.aeregnskap.invoicing;

import java.io.IOException;
import java.util.Optional;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.documents.Documents;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyProfiles;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.identity.IdentityConfirmation;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

/** Opplysninger om selgeren som må stå på fakturaen: adresse og kontonummer. */
@Service
class InvoiceSettings {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final Invoices invoices;
    private final JdbcClient jdbc;
    private final CompanyProfiles profiles;
    private final AuditLog audit;
    private final Documents documents;
    private final Sellers sellers;
    private final FeatureService features;
    private final IdentityConfirmation confirmation;

    InvoiceSettings(Invoices invoices, JdbcClient jdbc, CompanyProfiles profiles, AuditLog audit, Documents documents,
                    Sellers sellers, FeatureService features, IdentityConfirmation confirmation) {
        this.invoices = invoices;
        this.jdbc = jdbc;
        this.profiles = profiles;
        this.audit = audit;
        this.documents = documents;
        this.sellers = sellers;
        this.features = features;
        this.confirmation = confirmation;
    }

    /** {@code complete} er sann når fakturaer kan utstedes */
    record SettingsView(String companyName, String orgNumber, boolean vatRegistered, String addressLine, String postalCode,
                        String city, String bankAccount, String email, String phone, boolean complete, int version,
                        boolean hasLogo, String accentColor, InvoiceLayout layout, boolean layoutsEnabled,
                        String letterheadFilename, String swift, String ourReference, String iban) {
    }

    record SettingsRequest(String addressLine, String postalCode, String city, String bankAccount, String email,
                           String phone, Integer version, String accentColor, InvoiceLayout layout,
                           String swift, String ourReference) {
    }

    private static final java.util.regex.Pattern COLOR = java.util.regex.Pattern.compile("#[0-9A-F]{6}");

    SettingsView get() {
        return invoices.inCompany(companyId -> view());
    }

    SettingsView save(SettingsRequest r) {
        String address = required(r.addressLine(), 200, "INVALID_ADDRESS", "Skriv inn adressen (maks 200 tegn).");
        String postal = r.postalCode() == null ? "" : r.postalCode().strip();
        if (!postal.matches("[0-9]{4}")) {
            throw ApiProblem.invalid("INVALID_POSTAL_CODE", "Postnummeret har fire sifre.");
        }
        String city = required(r.city(), 100, "INVALID_CITY", "Skriv inn poststed.");
        String account = r.bankAccount() == null ? "" : r.bankAccount().replaceAll("[\\s.]", "");
        if (!validAccount(account)) {
            throw ApiProblem.invalid("INVALID_BANK_ACCOUNT", "Kontonummeret er ikke gyldig. Det har 11 sifre.");
        }
        String email = optional(r.email(), 254);
        if (email != null && !EMAIL.matcher(email).matches()) {
            throw ApiProblem.invalid("INVALID_EMAIL", "E-postadressen ser ikke riktig ut.");
        }
        String phone = optional(r.phone(), 30);
        String accent = accent(r.accentColor());
        String swift = r.swift() == null || r.swift().isBlank() ? null : r.swift().replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT);
        if (swift != null && !swift.matches("[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?")) {
            throw ApiProblem.invalid("INVALID_SWIFT", "SWIFT-koden har 8 eller 11 tegn, for eksempel DNBANOKK.");
        }
        String ourReference = optional(r.ourReference(), 100);
        return invoices.inCompany(companyId -> {
            // Kundene betaler til dette kontonummeret, så en åpen økt er ikke nok til å bytte det
            if (sellers.current().map(Sellers.Seller::bankAccount).filter(current -> !current.equals(account)).isPresent()) {
                confirmation.require();
            }
            InvoiceLayout layout = r.layout();
            if (layout != null) {
                requireLayouts();
                layout.validate();
                if (layout.template() == InvoiceLayout.Template.LETTERHEAD && sellers.current()
                    .map(Sellers.Seller::letterheadDocumentId).isEmpty()) {
                    throw ApiProblem.invalid("LETTERHEAD_MISSING", "Last opp brevarket før du velger det som mal.");
                }
            }
            int changed = jdbc.sql("""
                INSERT INTO company_invoice_settings (company_id, address_line, postal_code, city, bank_account, email, phone,
                    accent_color, swift, our_reference)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (company_id) DO UPDATE SET address_line = EXCLUDED.address_line, postal_code = EXCLUDED.postal_code,
                    city = EXCLUDED.city, bank_account = EXCLUDED.bank_account, email = EXCLUDED.email, phone = EXCLUDED.phone,
                    accent_color = EXCLUDED.accent_color, swift = EXCLUDED.swift, our_reference = EXCLUDED.our_reference,
                    updated_at = now(), version = company_invoice_settings.version + 1
                WHERE company_invoice_settings.version = ?
                """).params(companyId, address, postal, city, account, email, phone, accent, swift, ourReference, r.version() == null ? -1 : r.version())
                .update();
            if (changed == 0) {
                throw ApiProblem.conflict("STALE_VERSION", "Innstillingene er endret et annet sted. Last siden på nytt.");
            }
            if (layout != null) {
                jdbc.sql("""
                    UPDATE company_invoice_settings SET pdf_template = ?, pdf_font = ?, logo_right = ?,
                        margin_top = ?, margin_bottom = ?, margin_left = ?, margin_right = ?
                    WHERE company_id = current_company_id()
                    """).params(layout.columns()).update();
            }
            audit.record(AuditEvent.of("INVOICE_SETTINGS_UPDATED").company(companyId)
                .actor(CurrentUsers.current().map(u -> u.id()).orElse(null)));
            return view();
        });
    }

    private SettingsView view() {
        var profile = profiles.current();
        boolean enabled = features.enabled("fakturamaler");
        return jdbc.sql("""
            SELECT s.*, d.filename AS letterhead_filename
            FROM company_invoice_settings s LEFT JOIN documents d ON d.id = s.letterhead_document_id
            WHERE s.company_id = current_company_id()
            """)
            .query((rs, n) -> new SettingsView(profile.name(), profile.orgNumber(), profile.vatRegistered(),
                rs.getString("address_line"), rs.getString("postal_code"), rs.getString("city"), rs.getString("bank_account"),
                rs.getString("email"), rs.getString("phone"), true, rs.getInt("version"),
                rs.getObject("logo_document_id") != null, rs.getString("accent_color"), InvoiceLayout.read(rs, ""), enabled,
                rs.getString("letterhead_filename"), rs.getString("swift"), rs.getString("our_reference"),
                iban(rs.getString("bank_account"))))
            .optional()
            .orElse(new SettingsView(profile.name(), profile.orgNumber(), profile.vatRegistered(), null, null, null, null,
                null, null, false, -1, false, null, InvoiceLayout.DEFAULT, enabled, null, null, null, null));
    }

    /**
     * IBAN for et norsk kontonummer: «NO» + to kontrollsifre (ISO 13616, mod 97) + de 11 sifrene.
     * {@code null} når kontonummeret mangler.
     */
    static String iban(String account) {
        if (account == null || !account.matches("[0-9]{11}")) {
            return null;
        }
        // N = 23, O = 24; «NO00» flyttes bakerst
        int check = 98 - new java.math.BigInteger(account + "2324" + "00").mod(java.math.BigInteger.valueOf(97)).intValue();
        return "NO" + (check < 10 ? "0" : "") + check + account;
    }

    /** Tom betyr standardfarge. Lagres som «#RRGGBB» med store bokstaver. */
    static String accent(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String c = raw.strip().toUpperCase(java.util.Locale.ROOT);
        if (!COLOR.matcher(c).matches()) {
            throw ApiProblem.invalid("INVALID_COLOR", "Fargen må være en fargekode som #1F2937.");
        }
        return c;
    }

    /**
     * Ny logo. Lagres som ny fil (filer slettes aldri); fakturaer som allerede er utstedt beholder sin.
     * Krever at adresse og kontonummer er lagret først.
     */
    SettingsView uploadLogo(String filename, byte[] content) {
        return invoices.inCompany(companyId -> {
            requireSettings();
            java.util.UUID logo = documents.store(Documents.Purpose.LOGO, filename, content);
            jdbc.sql("UPDATE company_invoice_settings SET logo_document_id = ?, updated_at = now(), version = version + 1"
                + " WHERE company_id = current_company_id()").param(logo).update();
            audit.record(AuditEvent.of("INVOICE_LOGO_CHANGED").company(companyId)
                .actor(CurrentUsers.current().map(u -> u.id()).orElse(null)).detail("documentId", logo.toString()));
            return view();
        });
    }

    SettingsView removeLogo() {
        return invoices.inCompany(companyId -> {
            requireSettings();
            jdbc.sql("UPDATE company_invoice_settings SET logo_document_id = NULL, updated_at = now(), version = version + 1"
                + " WHERE company_id = current_company_id() AND logo_document_id IS NOT NULL").update();
            audit.record(AuditEvent.of("INVOICE_LOGO_REMOVED").company(companyId)
                .actor(CurrentUsers.current().map(u -> u.id()).orElse(null)));
            return view();
        });
    }

    SettingsView uploadLetterhead(String filename, byte[] content) {
        return invoices.inCompany(companyId -> {
            requireLayouts();
            requireSettings();
            java.util.UUID id = documents.store(Documents.Purpose.LETTERHEAD, filename, content);
            validateLetterhead(content);
            jdbc.sql("""
                UPDATE company_invoice_settings SET letterhead_document_id = ?, updated_at = now(), version = version + 1
                WHERE company_id = current_company_id()
                """).param(id).update();
            audit.record(AuditEvent.of("INVOICE_LETTERHEAD_CHANGED").company(companyId)
                .actor(CurrentUsers.current().map(u -> u.id()).orElse(null)).detail("documentId", id.toString()));
            return view();
        });
    }

    SettingsView removeLetterhead() {
        return invoices.inCompany(companyId -> {
            requireLayouts();
            jdbc.sql("""
                UPDATE company_invoice_settings SET letterhead_document_id = NULL,
                    pdf_template = CASE WHEN pdf_template = 'LETTERHEAD' THEN 'CLASSIC' ELSE pdf_template END,
                    updated_at = now(), version = version + 1
                WHERE company_id = current_company_id() AND letterhead_document_id IS NOT NULL
                """).update();
            audit.record(AuditEvent.of("INVOICE_LETTERHEAD_REMOVED").company(companyId)
                .actor(CurrentUsers.current().map(u -> u.id()).orElse(null)));
            return view();
        });
    }

    private void requireLayouts() {
        if (!features.enabled("fakturamaler")) {
            throw ApiProblem.featureOff();
        }
    }

    private static void validateLetterhead(byte[] bytes) {
        try {
            // Først i egen prosess med minnegrense. En PDF som fyller minnet, skal ikke kunne stoppe appen.
            no.aeregnskap.documents.IsolatedPdf.read(bytes, no.aeregnskap.documents.IsolatedPdf.Mode.IMPORT, 1, 0);
        } catch (IOException e) {
            throw ApiProblem.invalid("INVALID_LETTERHEAD", "Brevarket kunne ikke leses. Velg en gyldig PDF.");
        }
        try (var pdf = Loader.loadPDF(bytes)) {
            if (!pdf.isEncrypted() && pdf.getNumberOfPages() == 1) {
                var page = pdf.getPage(0);
                var box = page.getCropBox();
                if (page.getRotation() == 0 && page.getUserUnit() == 1
                    && Math.abs(box.getWidth() - PDRectangle.A4.getWidth()) < 3
                    && Math.abs(box.getHeight() - PDRectangle.A4.getHeight()) < 3) {
                    // Les siden nå, slik at en ugyldig innholdsstrøm avvises før brevarket tas i bruk.
                    try (var target = new org.apache.pdfbox.pdmodel.PDDocument()) {
                        new org.apache.pdfbox.multipdf.LayerUtility(target).importPageAsForm(pdf, 0);
                    }
                    return;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            throw ApiProblem.invalid("INVALID_LETTERHEAD", "Brevarket kunne ikke leses. Velg en gyldig PDF.");
        }
        throw ApiProblem.invalid("INVALID_LETTERHEAD", "Brevarket må være én stående A4-side uten passord.");
    }

    /** Nåværende logo som PNG */
    java.util.Optional<byte[]> logo() {
        return invoices.inCompany(companyId -> jdbc.sql("""
                SELECT d.content FROM company_invoice_settings s JOIN documents d ON d.id = s.logo_document_id
                WHERE s.company_id = current_company_id()""").query(byte[].class).optional());
    }

    /** Eksempelfaktura med dagens innstillinger. Forhåndsvisningen i nettleseren (FakturaArk.tsx) bruker det samme eksempelet. */
    byte[] preview() {
        IssuedInvoice sample = invoices.inCompany(companyId -> {
            Sellers.Seller s = sellers.require();
            byte[] logo = documents.load(s.logoDocumentId()).map(Documents.StoredDocument::content).orElse(null);
            byte[] letterhead = s.layout().template() == InvoiceLayout.Template.LETTERHEAD
                ? documents.load(s.letterheadDocumentId()).map(Documents.StoredDocument::content).orElseThrow() : null;
            java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Europe/Oslo"));
            boolean vat = s.vatRegistered();
            var lines = java.util.List.of(sampleLine(1, "Konsulenttimer", "2", "time", "1250.00", "2500.00", "625.00", vat),
                sampleLine(2, "Oppmøte", "1", "stk", "500.00", "500.00", "125.00", vat),
                sampleLine(3, "Skriftlig rapport", "1", "stk", "1000.00", "1000.00", "250.00", vat));
            var net = new java.math.BigDecimal("4000.00");
            var vatAmount = new java.math.BigDecimal(vat ? "1000.00" : "0.00");
            return new IssuedInvoice(java.util.UUID.randomUUID(), "INVOICE", "EKS-001", null, null,
                new IssuedInvoice.Seller(s.name(), s.orgNumber(), vat, s.address(), s.bankAccount(), s.email(), s.phone(),
                    new IssuedInvoice.Address(s.addressLine(), s.postalCode(), s.city()), s.businessRegistered(),
                    s.accentColor(), logo, s.layout(), letterhead, s.swift(), s.ourReference()),
                today, today.plusDays(14), today, null, "EMAIL", "Ola Nordmann", "Dette er en eksempelfaktura. Den er ikke utstedt.",
                null, "Eksempelkunde AS", "999000029", "post@eksempel.no", "Storgata 1, 0155 Oslo",
                new IssuedInvoice.Address("Storgata 1", "0155", "Oslo"), net, vatAmount, net.add(vatAmount),
                lines);
        });
        try {
            return InvoicePdf.render(sample);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Kunne ikke lage PDF", e);
        }
    }

    private static IssuedInvoice.Line sampleLine(int number, String text, String quantity, String unit, String price, String net,
                                                 String vatAmount, boolean vat) {
        return new IssuedInvoice.Line(number, text, new java.math.BigDecimal(quantity), unit, new java.math.BigDecimal(price), vat ? "3" : "6",
            new java.math.BigDecimal(net), new java.math.BigDecimal(vat ? vatAmount : "0.00"), java.math.BigDecimal.ZERO);
    }

    private void requireSettings() {
        if (sellers.current().isEmpty()) {
            throw ApiProblem.invalid("INVOICE_SETTINGS_MISSING", "Lagre adresse og kontonummer først.");
        }
    }

    /** Norsk kontonummer: 11 sifre, modulus 11 med vekter 5,4,3,2,7,6,5,4,3,2 */
    static boolean validAccount(String account) {
        if (!account.matches("[0-9]{11}")) {
            return false;
        }
        int[] weights = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2};
        int sum = 0;
        for (int i = 0; i < 10; i++) {
            sum += (account.charAt(i) - '0') * weights[i];
        }
        int check = 11 - sum % 11;
        if (check == 11) {
            check = 0;
        }
        return check != 10 && check == account.charAt(10) - '0';
    }

    private static String required(String raw, int max, String code, String message) {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty() || s.length() > max) {
            throw ApiProblem.invalid(code, message);
        }
        return s;
    }

    private static String optional(String raw, int max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        if (s.length() > max) {
            throw ApiProblem.invalid("TOO_LONG", "Teksten er for lang.");
        }
        return s;
    }

    static String formatAccount(String account) {
        return account == null ? "" : account.substring(0, 4) + "." + account.substring(4, 6) + "." + account.substring(6);
    }

}
