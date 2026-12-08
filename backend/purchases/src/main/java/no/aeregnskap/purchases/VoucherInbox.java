package no.aeregnskap.purchases;

import java.time.Duration;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyProfiles;
import no.aeregnskap.documents.Documents;
import no.aeregnskap.platform.FeatureService;

/**
 * Veien inn for bilag, både fra e-post og opplasting: {@link #open} henter det vi trenger om foretaket, {@link #read} leser
 * og sorterer uten å holde en transaksjon åpen, og {@code receive} lagrer. Resultatet er alltid et utkast eller et vedlegg
 * i «Andre vedlegg»; brukeren går gjennom og bokfører selv.
 */
@Component
public class VoucherInbox {

    static final String AUTOPILOT = "bilagsautopilot";
    private static final Duration EMAIL_WAIT = Duration.ofSeconds(60);
    private static final Duration UPLOAD_WAIT = Duration.ofSeconds(10);

    /** Det som trengs for å lese bilag for ett foretak. Gjelder bare foretaket som var satt da den ble laget. */
    public static final class Intake {
        private final UUID company;
        private final VoucherReader.Settings settings;
        private final SupplierMatch suppliers;
        private final boolean autopilot;

        private Intake(UUID company, VoucherReader.Settings settings, SupplierMatch suppliers, boolean autopilot) {
            this.company = company;
            this.settings = settings;
            this.suppliers = suppliers;
            this.autopilot = autopilot;
        }

        public boolean knowsSender(String from) {
            return suppliers.knowsSender(from);
        }

        /** Om innholdet i vedlegg fra ukjente avsendere kan gi treff på en leverandør */
        public boolean canRecognize() {
            return autopilot && settings.fields() && !suppliers.suppliers().isEmpty();
        }
    }

    /** Et vedlegg som er lest, men ikke lagret */
    public static final class Read {
        private final UUID company;
        private final String filename;
        private final byte[] content;
        private final VoucherSuggestion suggestion;
        private final UUID supplier;
        private final boolean autopilot;

        private Read(Intake intake, String filename, byte[] content, VoucherSuggestion suggestion, UUID supplier) {
            this.company = intake.company;
            this.autopilot = intake.autopilot;
            this.filename = filename;
            this.content = content;
            this.suggestion = suggestion;
            this.supplier = supplier;
        }

        /** Et annet bilag ble lest hele tiden. Prøv igjen senere. */
        public boolean busy() {
            return "BUSY".equals(suggestion.source());
        }

        public boolean knownSupplier() {
            return supplier != null;
        }
    }

    private final JdbcClient jdbc;
    private final Documents documents;
    private final AuditLog audit;
    private final CompanyProfiles profiles;
    private final FeatureService features;
    private final VoucherReader reader;
    private final StoredReadings readings;

    VoucherInbox(JdbcClient jdbc, Documents documents, AuditLog audit, CompanyProfiles profiles, FeatureService features,
                 VoucherReader reader, StoredReadings readings) {
        this.jdbc = jdbc;
        this.documents = documents;
        this.audit = audit;
        this.profiles = profiles;
        this.features = features;
        this.reader = reader;
        this.readings = readings;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Intake open() {
        UUID company = jdbc.sql("SELECT current_company_id()").query(UUID.class).single();
        var suppliers = new SupplierMatch(jdbc.sql("SELECT id, name, org_number, bank_account, email FROM suppliers WHERE archived_at IS NULL")
            .query((rs, n) -> new SupplierMatch.Known(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("org_number"),
                rs.getString("bank_account"), rs.getString("email"))).list());
        var profile = profiles.current();
        return new Intake(company, new VoucherReader.Settings(
            new TextVoucherReader.Buyer(profile.orgNumber(), profile.name(), suppliers.orgNumbers()),
            features.enabled("bilagsocr"), features.enabled("bilagsavlesing")), suppliers, features.enabled(AUTOPILOT));
    }

    /** Leser vedlegget. Kalles uten transaksjon: avlesingen kan ta flere sekunder. */
    public Read read(Intake intake, String filename, byte[] content, String from) {
        return read(intake, filename, content, from, EMAIL_WAIT);
    }

    Read readUpload(Intake intake, String filename, byte[] content) {
        return read(intake, filename, content, null, UPLOAD_WAIT);
    }

    /** Leser et lagret bilag på nytt */
    VoucherSuggestion readSuggestion(Intake intake, Documents.StoredDocument file) {
        return reader.read(file.contentType(), file.filename(), file.content(), intake.settings, UPLOAD_WAIT);
    }

    private Read read(Intake intake, String filename, byte[] content, String from, Duration wait) {
        String type = Documents.contentType(content);
        var suggestion = type == null ? VoucherSuggestion.unavailable("UNKNOWN", "Filtypen kan ikke leses.")
            : reader.read(type, filename, content, intake.settings, wait);
        return new Read(intake, filename, content, suggestion, intake.autopilot ? intake.suppliers.find(suggestion, from) : null);
    }

    /** Lagrer et vedlegg fra e-post. Gir {@code true} når det skal gås gjennom, {@code false} når det ligger i «Andre vedlegg». */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean receiveFromEmail(Read read, String from) {
        boolean other = read.autopilot && read.suggestion.kind() == VoucherKind.OTHER;
        UUID id = store(read, "EMAIL", from == null ? null : from.substring(0, Math.min(from.length(), 254)), other);
        audit.record(AuditEvent.of("VOUCHER_RECEIVED_BY_EMAIL").company(read.company).detail("voucherId", id.toString())
            .detail("sortedAs", other ? "OTHER" : "REVIEW"));
        return !other;
    }

    /** Det brukeren laster opp selv, legges alltid til gjennomgang */
    @Transactional(propagation = Propagation.MANDATORY)
    UUID receiveUpload(Read read) {
        return store(read, "UPLOAD", null, false);
    }

    private UUID store(Read read, String source, String from, boolean other) {
        UUID company = jdbc.sql("SELECT current_company_id()").query(UUID.class).single();
        if (!company.equals(read.company)) {
            throw new IllegalStateException("Bilaget ble lest for et annet foretak");
        }
        UUID document = documents.store(Documents.Purpose.VOUCHER, read.filename, read.content);
        // Leverandøren kan være arkivert mens bilaget ble lest
        UUID supplier = read.supplier == null || other ? null
            : jdbc.sql("SELECT id FROM suppliers WHERE id = ? AND archived_at IS NULL").param(read.supplier).query(UUID.class).optional().orElse(null);
        boolean keep = read.autopilot && !read.busy() && !read.suggestion.fields().isEmpty();
        return jdbc.sql("""
            INSERT INTO vouchers (company_id, document_id, source, received_from, kind, reading, supplier_id, set_aside_at)
            VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, CASE WHEN ? THEN now() END) RETURNING id""")
            .params(company, document, source, from, read.suggestion.kind().name(), keep ? readings.write(read.suggestion) : null, supplier, other)
            .query(UUID.class).single();
    }
}
