package no.aeregnskap.purchases;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.accounting.Ledger;
import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.company.CompanyProfiles;
import no.aeregnskap.documents.Documents;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

@Service
class Vouchers {
    private static final String SELECT = """
        SELECT v.*, d.filename, d.content_type, e.fiscal_year, e.entry_number,
            original.id AS original_id,
            payment.id AS payment_id, payment.entry_date AS payment_date, reversal.id AS reversal_id,
            coalesce(v.supplier_name, s.name) AS display_supplier
        FROM vouchers v
        JOIN documents d ON d.id = v.document_id
        LEFT JOIN suppliers s ON s.id = v.supplier_id
        LEFT JOIN journal_entries e ON e.id = v.journal_id
        LEFT JOIN journal_entries payment ON payment.source_id = v.id AND payment.source_type = 'VOUCHER_PAYMENT'
        LEFT JOIN journal_entries reversal ON reversal.source_id = v.id AND reversal.source_type = 'VOUCHER_REVERSAL'
        LEFT JOIN LATERAL (
            SELECT o.id FROM vouchers o JOIN documents od ON od.id = o.document_id
            WHERE v.journal_id IS NULL AND o.id <> v.id AND o.rejected_at IS NULL AND o.set_aside_at IS NULL
              AND (o.journal_id IS NOT NULL OR (o.created_at, o.id) < (v.created_at, v.id))
              AND (od.sha256 = d.sha256 OR (
                   lower(coalesce(o.invoice_number, o.reading #>> '{fields,invoiceNumber,value}'))
                       = lower(coalesce(v.invoice_number, v.reading #>> '{fields,invoiceNumber,value}'))
                   AND coalesce(o.supplier_id::text, lower(o.supplier_name), o.reading #>> '{fields,supplierOrg,value}')
                       = coalesce(v.supplier_id::text, lower(v.supplier_name), v.reading #>> '{fields,supplierOrg,value}')))
            ORDER BY (o.journal_id IS NULL), o.created_at, o.id LIMIT 1
        ) original ON true
        """;

    private final CompanyContext context;
    private final CompanyProfiles profiles;
    private final FeatureService features;
    private final JdbcClient jdbc;
    private final Documents documents;
    private final Ledger ledger;
    private final AuditLog audit;
    private final Clock clock;
    private final VoucherInbox inbox;
    private final StoredReadings readings;
    private final ExchangeRates rates;

    Vouchers(CompanyContext context, CompanyProfiles profiles, FeatureService features, JdbcClient jdbc,
             Documents documents, Ledger ledger, AuditLog audit, Clock clock,
             VoucherInbox inbox, StoredReadings readings, ExchangeRates rates) {
        this.context = context;
        this.profiles = profiles;
        this.features = features;
        this.jdbc = jdbc;
        this.documents = documents;
        this.ledger = ledger;
        this.audit = audit;
        this.clock = clock;
        this.inbox = inbox;
        this.readings = readings;
        this.rates = rates;
    }

    record Account(String number, String name) { }

    record UsedAccount(String account, int vatRate, boolean foreignService) { }

    record Summary(UUID id, String filename, String contentType, UUID supplierId, String supplierName, String invoiceNumber,
                   LocalDate invoiceDate, LocalDate dueDate, BigDecimal grossTotal, String status, String postingNumber,
                   LocalDate paidDate, String source, String receivedFrom, java.time.Instant receivedAt,
                   java.time.Instant rejectedAt, String rejectReason, boolean notInvoice, boolean duplicate, VoucherKind kind, ReadValues read,
                   UUID originalId, java.time.Instant deletesAt, String currency, BigDecimal foreignTotal) { }

    /** Det som ble lest av, til listen. Brukeren har ikke kontrollert det ennå. */
    record ReadValues(String supplierName, String invoiceNumber, String invoiceDate, String dueDate, String grossTotal,
                      String currency, String foreignTotal) { }

    record RejectRequest(List<UUID> ids, String reason) { }

    record View(Summary voucher, String bankAccount, String kid, boolean paidAtPurchase,
                int version, List<VoucherAmounts.Input> lines, VoucherSuggestion reading,
                BigDecimal exchangeRate, LocalDate exchangeDate) { }

    record Request(UUID supplierId, String invoiceNumber, LocalDate invoiceDate, LocalDate dueDate,
                   String bankAccount, String kid, BigDecimal grossTotal, boolean paidAtPurchase,
                   Integer version, List<VoucherAmounts.Input> lines, Boolean accountChecked, Boolean notCreditNote,
                   String currency, BigDecimal foreignTotal) { }

    /**
     * @param accountChecked brukeren har sjekket et kontonummer som er et annet enn det lagrede
     * @param amount kroner som ble trukket fra kontoen, når fakturaen er i utenlandsk valuta
     */
    record DatedAction(LocalDate date, String reason, Boolean accountChecked, BigDecimal amount) { }

    ExchangeRates.Rate exchangeRate(String currency, LocalDate date) {
        inCompany(company -> {
            if (!features.enabled("valuta")) throw ApiProblem.featureOff();
            return company;
        });
        if (!ExchangeRates.CURRENCIES.contains(currency) || date.getYear() < 2000) {
            throw ApiProblem.invalid("INVALID_CURRENCY", "Velg en valuta fra listen og en gyldig dato.");
        }
        return rates.find(currency, date).orElseThrow(() -> ApiProblem.notFound("Valutakursen"));
    }

    List<Summary> list() {
        return inCompany(company -> jdbc.sql(SELECT + " ORDER BY v.created_at DESC, v.id").query((rs, row) -> summary(rs)).list());
    }

    /** Avviser ubokførte bilag. De slettes ikke, og kan hentes tilbake. */
    List<Summary> reject(RejectRequest request) {
        var ids = request == null || request.ids() == null ? List.<UUID>of() : request.ids();
        if (ids.isEmpty() || ids.size() > 200) {
            throw ApiProblem.invalid("INVALID_SELECTION", "Velg mellom 1 og 200 bilag.");
        }
        var reason = request.reason() == null ? "OTHER" : request.reason();
        if (!List.of("NOT_INVOICE", "DUPLICATE", "PRIVATE", "OTHER").contains(reason)) {
            throw ApiProblem.invalid("INVALID_REASON", "Ugyldig grunn.");
        }
        return inCompany(company -> {
            for (UUID id : new java.util.LinkedHashSet<>(ids)) {
                lock(id);
                var status = view(id).voucher().status();
                if (status.equals("REJECTED")) {
                    continue;
                }
                if (status.equals("OTHER")) {
                    throw setAside();
                }
                if (!status.equals("DRAFT")) {
                    throw ApiProblem.conflict("VOUCHER_POSTED", "Bokførte bilag kan ikke avvises. Bruk «Korriger bilag».");
                }
                jdbc.sql("UPDATE vouchers SET rejected_at = now(), reject_reason = ?, updated_at = now(), version = version + 1 WHERE id = ?")
                    .params(reason, id).update();
                audit.record(AuditEvent.of("VOUCHER_REJECTED").company(company).actor(CurrentUsers.current().map(u -> u.id()).orElse(null))
                    .detail("voucherId", id.toString()).detail("reason", reason));
            }
            return jdbc.sql(SELECT + " WHERE v.id = ANY(?) ORDER BY v.created_at DESC")
                .param(ids.toArray(UUID[]::new)).query((rs, row) -> summary(rs)).list();
        });
    }

    /** Henter avviste bilag og «Andre vedlegg» til gjennomgang */
    List<Summary> restore(RejectRequest request) {
        var ids = request == null || request.ids() == null ? List.<UUID>of() : request.ids();
        if (ids.isEmpty() || ids.size() > 200) {
            throw ApiProblem.invalid("INVALID_SELECTION", "Velg mellom 1 og 200 bilag.");
        }
        return inCompany(company -> {
            for (UUID id : new java.util.LinkedHashSet<>(ids)) {
                lock(id);
                // Brukeren har sett på vedlegget, så sorteringen vår gjelder ikke lenger når den sa «ikke faktura»
                int moved = jdbc.sql("""
                    UPDATE vouchers SET rejected_at = NULL, reject_reason = NULL, set_aside_at = NULL, kind = nullif(kind, 'OTHER'),
                        updated_at = now(), version = version + 1
                    WHERE id = ? AND (rejected_at IS NOT NULL OR set_aside_at IS NOT NULL)""").param(id).update();
                if (moved > 0) {
                    record("VOUCHER_RESTORED", company, id);
                }
            }
            return jdbc.sql(SELECT + " WHERE v.id = ANY(?) ORDER BY v.created_at DESC")
                .param(ids.toArray(UUID[]::new)).query((rs, row) -> summary(rs)).list();
        });
    }

    List<Account> accounts() {
        return inCompany(company -> expenseAccounts());
    }

    /** Kontoene foretaket sist brukte på bilag fra leverandøren, nyeste først. Korrigerte bilag teller ikke. */
    List<UsedAccount> usedAccounts(UUID supplier) {
        return inCompany(company -> jdbc.sql("""
            SELECT l.account_number, l.vat_rate, l.foreign_service
            FROM voucher_lines l JOIN vouchers v ON v.id = l.voucher_id
            WHERE v.supplier_id = ? AND v.journal_id IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM journal_entries r WHERE r.source_type = 'VOUCHER_REVERSAL' AND r.source_id = v.id)
            GROUP BY l.account_number, l.vat_rate, l.foreign_service
            ORDER BY max(v.updated_at) DESC, count(*) DESC, l.account_number LIMIT 3
            """).param(supplier).query((rs, row) -> new UsedAccount(rs.getString("account_number"), rs.getInt("vat_rate"),
                rs.getBoolean("foreign_service"))).list());
    }

    View upload(String filename, byte[] bytes) {
        var intake = inCompany(company -> inbox.open());
        var read = inbox.readUpload(intake, filename, bytes);
        return inCompany(company -> {
            UUID id = inbox.receiveUpload(read);
            record("VOUCHER_UPLOADED", company, id);
            return view(id);
        });
    }

    View get(UUID id) {
        return inCompany(company -> view(id));
    }

    VoucherSuggestion extract(UUID id) {
        // Finn bytes og foretak i en kort RLS-transaksjon før dokumentet behandles.
        record Input(Documents.StoredDocument file, VoucherInbox.Intake intake) { }
        var input = inCompany(company -> {
            if (!features.enabled("bilagsavlesing")) throw ApiProblem.featureOff();
            requireDraft(id);
            return new Input(fileInCompany(id), inbox.open());
        });
        var read = inbox.readSuggestion(input.intake(), input.file());
        if (!read.fields().isEmpty()) {
            inCompany(company -> {
                lock(id);
                requireDraft(id);
                // Er sorteringen fjernet av brukeren, settes den ikke på nytt
                return jdbc.sql("UPDATE vouchers SET reading = ?::jsonb, kind = CASE WHEN kind IS NULL THEN NULL ELSE ? END WHERE id = ?")
                    .params(readings.write(read), read.kind().name(), id).update();
            });
        }
        return read;
    }

    private void requireDraft(UUID id) {
        if (!view(id).voucher().status().equals("DRAFT")) {
            throw ApiProblem.conflict("VOUCHER_POSTED", "Avlesing er tilgjengelig for bilag som ikke er bokført.");
        }
    }

    Documents.StoredDocument file(UUID id) {
        return inCompany(company -> fileInCompany(id));
    }

    /** Filtype og innholdssum uten selve filen. Brukes til å finne ferdige forhåndsvisninger uten å laste inn filen. */
    record FileKey(String contentType, String sha256) { }

    FileKey fileKey(UUID id) {
        return inCompany(company -> jdbc.sql("""
                SELECT d.content_type, d.sha256 FROM vouchers v JOIN documents d ON d.id = v.document_id WHERE v.id = ?""")
            .param(id).query((rs, row) -> new FileKey(rs.getString(1), rs.getString(2))).optional()
            .orElseThrow(() -> ApiProblem.notFound("Bilaget")));
    }

    private Documents.StoredDocument fileInCompany(UUID id) {
        var fileId = jdbc.sql("SELECT document_id FROM vouchers WHERE id = ?").param(id).query(UUID.class).optional()
            .orElseThrow(() -> ApiProblem.notFound("Bilaget"));
        return documents.load(fileId).orElseThrow(() -> ApiProblem.notFound("Bilagsfilen"));
    }

    View save(UUID id, Request request, boolean post) {
        return inCompany(company -> {
            lock(id);
            var current = view(id);
            if (current.voucher().status().equals("REJECTED")) {
                throw ApiProblem.conflict("VOUCHER_REJECTED", "Bilaget er avvist. Hent det tilbake til gjennomgang først.");
            }
            if (current.voucher().status().equals("OTHER")) {
                throw setAside();
            }
            if (!current.voucher().status().equals("DRAFT")) {
                if (post && current.version() == (request.version() == null ? -1 : request.version() + 1)
                    && !current.voucher().status().equals("REVERSED")) {
                    return current;
                }
                throw ApiProblem.conflict("VOUCHER_POSTED", "Bilaget er bokført. Bruk korrigering for å motpostere det.");
            }
            if (request.version() == null || current.version() != request.version()) {
                throw ApiProblem.conflict("STALE_VERSION", "Bilaget er endret et annet sted. Last siden på nytt.");
            }

            var supplier = supplier(request.supplierId(), post);
            var number = text(request.invoiceNumber(), 100);
            var invoiceDate = request.invoiceDate();
            var dueDate = request.dueDate();
            validateDates(invoiceDate, dueDate);
            var gross = request.grossTotal() == null ? null : VoucherAmounts.amount(request.grossTotal(), false);
            String currency = text(request.currency(), 3);
            var foreign = currency == null ? null : request.foreignTotal();
            if (currency != null) {
                if (!features.enabled("valuta")) throw ApiProblem.featureOff();
                if (!ExchangeRates.CURRENCIES.contains(currency)) {
                    throw ApiProblem.invalid("INVALID_CURRENCY", "Velg en valuta fra listen.");
                }
                if (foreign != null) {
                    foreign = VoucherAmounts.amount(foreign, false);
                } else if (post) {
                    throw ApiProblem.invalid("FOREIGN_TOTAL_REQUIRED", "Fyll inn beløpet på fakturaen i " + currency + ".");
                }
            }
            var rate = foreign == null || gross == null || invoiceDate == null ? null
                : rates.matching(currency, invoiceDate, foreign, gross).orElse(null);
            var accounts = new HashSet<>(expenseAccounts().stream().map(Account::number).toList());
            var lines = VoucherAmounts.verify(request.lines(), accounts, profiles.current().vatRegistered(), post);

            if (lines.stream().anyMatch(VoucherAmounts.Input::foreignService) && !features.enabled("utlandskjop")) {
                throw ApiProblem.featureOff();
            }

            var bankAccount = digits(request.bankAccount(), "[0-9]{11}", "INVALID_BANK_ACCOUNT", "Kontonummeret må ha 11 sifre.");
            boolean otherAccount = false;
            UUID journal = null;
            if (post) {
                requirePurchase(current.voucher(), request.notCreditNote());
                if (supplier == null || invoiceDate == null || gross == null || lines.isEmpty()) {
                    throw ApiProblem.invalid("VOUCHER_INCOMPLETE", "Velg leverandør og dato, og fyll inn beløpet og minst én linje.");
                }
                var lineTotal = lines.stream().map(VoucherAmounts.Input::gross).reduce(BigDecimal.ZERO, BigDecimal::add);
                if (lineTotal.compareTo(gross) != 0) {
                    throw ApiProblem.invalid("TOTAL_MISMATCH", "Summen av linjene må stemme med totalbeløpet på bilaget.");
                }
                requireUniqueInvoice(id, supplier.id(), number);
                if (request.paidAtPurchase()) {
                    otherAccount = checkAccount(supplier.id(), bankAccount, request.accountChecked());
                }
                var name = description("Bilag", supplier.name(), number);
                journal = ledger.post(new JournalDraft(invoiceDate, name, "VOUCHER", id,
                    VoucherAmounts.postings(lines, gross, request.paidAtPurchase()))).id();
            }

            jdbc.sql("DELETE FROM voucher_lines WHERE voucher_id = ?").param(id).update();
            int position = 0;
            for (var line : lines) {
                jdbc.sql("""
                    INSERT INTO voucher_lines (company_id, voucher_id, position, description, account_number, gross, vat_rate, vat_amount, foreign_service)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """).params(company, id, ++position, line.description(), line.account(), line.gross(), line.vatRate(),
                        line.vatAmount(), line.foreignService()).update();
            }
            jdbc.sql("""
                UPDATE vouchers SET supplier_id = ?, supplier_name = ?, invoice_number = ?, invoice_date = ?, due_date = ?,
                    bank_account = ?, kid = ?, gross_total = ?, paid_at_purchase = ?, journal_id = ?,
                    currency = ?, foreign_total = ?, exchange_rate = ?, exchange_date = ?, version = version + 1,
                    updated_at = now() WHERE id = ?
                """).params(request.supplierId(), post ? supplier.name() : null, number, invoiceDate, dueDate,
                    bankAccount, digits(request.kid(), "[0-9]{2,25}", "INVALID_KID", "KID må ha 2–25 sifre."),
                    gross, request.paidAtPurchase(), journal, currency, foreign, rate == null ? null : rate.rate(), rate == null ? null : rate.date(), id).update();
            record(post ? "VOUCHER_POSTED" : "VOUCHER_DRAFT_UPDATED", company, id);
            if (otherAccount) {
                record("VOUCHER_ACCOUNT_CHECKED", company, id);
            }
            return view(id);
        });
    }

    View pay(UUID id, DatedAction request) {
        return inCompany(company -> {
            lock(id);
            var current = view(id);
            var voucher = current.voucher();
            if (voucher.status().equals("PAID")) {
                return current;
            }
            if (!voucher.status().equals("POSTED")) {
                throw ApiProblem.conflict("VOUCHER_NOT_PAYABLE", "Bilaget må være bokført og ubetalt.");
            }
            var date = actionDate(request.date(), voucher.invoiceDate());
            boolean otherAccount = checkAccount(voucher.supplierId(), current.bankAccount(), request.accountChecked());
            var lines = VoucherAmounts.payment(voucher.grossTotal(), paidAmount(voucher, request.amount()));
            ledger.post(new JournalDraft(date, description("Betaling av bilag", voucher.supplierName(), voucher.invoiceNumber()),
                "VOUCHER_PAYMENT", id, lines));
            record("VOUCHER_PAYMENT_POSTED", company, id);
            if (otherAccount) {
                record("VOUCHER_ACCOUNT_CHECKED", company, id);
            }
            return view(id);
        });
    }

    /** Bare en faktura i utenlandsk valuta kan koste noe annet enn det som er bokført */
    private static BigDecimal paidAmount(Summary voucher, BigDecimal amount) {
        if (amount == null) {
            return voucher.grossTotal();
        }
        var paid = VoucherAmounts.amount(amount, false);
        var gross = voucher.grossTotal();
        if (voucher.currency() == null && paid.compareTo(gross) != 0) {
            throw ApiProblem.invalid("INVALID_PAID_AMOUNT", "Beløpet må være det samme som på fakturaen.");
        }
        // Så stor forskjell er ikke kurs. Oftest er beløpet skrevet i feil valuta.
        if (paid.subtract(gross).abs().compareTo(gross.multiply(new BigDecimal("0.25"))) > 0) {
            throw ApiProblem.invalid("PAID_AMOUNT_TOO_FAR", "Beløpet er langt unna det bokførte. Skriv det som ble trukket fra kontoen, i norske kroner.");
        }
        return paid;
    }

    /**
     * Falske fakturaer har ofte riktig navn, men et nytt kontonummer. Er det et annet enn det lagrede, må brukeren ha
     * bekreftet det før betalingen bokføres. Gir {@code true} når det var et annet nummer.
     */
    private boolean checkAccount(UUID supplier, String account, Boolean checked) {
        boolean other = account != null && jdbc.sql("SELECT bank_account FROM suppliers WHERE id = ? AND bank_account IS NOT NULL")
            .param(supplier).query(String.class).optional().filter(saved -> !saved.equals(account)).isPresent();
        if (other && !Boolean.TRUE.equals(checked)) {
            throw ApiProblem.conflict("ACCOUNT_NOT_CHECKED",
                "Kontonummeret på fakturaen er et annet enn det du har lagret. Bekreft at du har sjekket det.");
        }
        return other;
    }

    View reverse(UUID id, DatedAction request) {
        return inCompany(company -> {
            lock(id);
            var current = view(id);
            var voucher = current.voucher();
            if (voucher.status().equals("REVERSED")) {
                return current;
            }
            if (List.of("DRAFT", "REJECTED", "OTHER").contains(voucher.status())) {
                throw ApiProblem.conflict("VOUCHER_NOT_POSTED", "Bilaget er ikke bokført.");
            }
            var date = actionDate(request.date(), voucher.paidDate() == null ? voucher.invoiceDate() : voucher.paidDate());
            var reason = text(request.reason(), 180);
            if (reason == null) {
                throw ApiProblem.invalid("REASON_REQUIRED", "Skriv hvorfor bilaget korrigeres.");
            }
            var description = description("Korrigering av bilag", voucher.postingNumber(), reason);
            if (voucher.paidDate() != null && !current.paidAtPurchase()) {
                reverseEntry(id, date, "VOUCHER_PAYMENT", "VOUCHER_PAYMENT_REVERSAL", description);
            }
            reverseEntry(id, date, "VOUCHER", "VOUCHER_REVERSAL", description);
            record("VOUCHER_REVERSED", company, id);
            return view(id);
        });
    }

    private void reverseEntry(UUID id, LocalDate date, String source, String type, String description) {
        var reversed = jdbc.sql("""
            SELECT l.account_number, l.debit, l.credit, l.vat_code, l.description
            FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id
            WHERE e.source_id = ? AND e.source_type = ? ORDER BY l.line_number
            """).params(id, source).query((rs, n) -> new JournalDraft.Line(rs.getString("account_number"),
                rs.getBigDecimal("credit"), rs.getBigDecimal("debit"), rs.getString("vat_code"), null,
                rs.getString("description"))).list();
        ledger.post(new JournalDraft(date, description, type, id, reversed));
    }

    /**
     * En kreditnota er penger tilbake. Bokført som et kjøp ville den gitt dobbel kostnad og feil MVA. Er den lest fra en PDF,
     * kan sorteringen ta feil, og brukeren kan si fra. En EHF-kreditnota er alltid en kreditnota.
     */
    private static void requirePurchase(Summary voucher, Boolean notCreditNote) {
        if (voucher.kind() == VoucherKind.CREDIT_NOTE
            && (voucher.contentType().equals("application/xml") || !Boolean.TRUE.equals(notCreditNote))) {
            throw ApiProblem.conflict("CREDIT_NOTE", "Dette er en kreditnota og kan ikke bokføres som et kjøp.");
        }
    }

    private static ApiProblem setAside() {
        return ApiProblem.conflict("VOUCHER_SET_ASIDE", "Vedlegget ligger i «Andre vedlegg». Flytt det til gjennomgang først.");
    }

    private record Supplier(UUID id, String name) { }

    private Supplier supplier(UUID id, boolean posting) {
        if (id == null) {
            return null;
        }
        return jdbc.sql("SELECT id, name FROM suppliers WHERE id = ? AND archived_at IS NULL"
                + (posting ? " FOR NO KEY UPDATE" : ""))
            .param(id).query((rs, r) -> new Supplier(rs.getObject("id", UUID.class), rs.getString("name")))
            .optional().orElseThrow(() -> ApiProblem.invalid("INVALID_SUPPLIER", "Velg en aktiv leverandør i registeret."));
    }

    private void requireUniqueInvoice(UUID id, UUID supplier, String number) {
        // Leverandørraden er låst, så to samtidige forsøk kan ikke bokføre samme faktura.
        boolean duplicate = jdbc.sql("""
            SELECT EXISTS (
                SELECT 1 FROM vouchers v JOIN documents d ON d.id = v.document_id
                WHERE v.supplier_id = ? AND v.id <> ? AND v.journal_id IS NOT NULL
                    AND (lower(v.invoice_number) = lower(?) OR d.sha256 = (
                        SELECT original.sha256 FROM vouchers pending JOIN documents original ON original.id = pending.document_id
                        WHERE pending.id = ?
                    ))
                    AND NOT EXISTS (SELECT 1 FROM journal_entries r WHERE r.source_type = 'VOUCHER_REVERSAL' AND r.source_id = v.id)
            )
            """).params(supplier, id, number, id).query(Boolean.class).single();
        if (duplicate) {
            throw ApiProblem.conflict("DUPLICATE_VOUCHER", "Samme fil eller fakturanummer er allerede bokført for leverandøren.");
        }
    }

    private void lock(UUID id) {
        jdbc.sql("SELECT id FROM vouchers WHERE id = ? FOR UPDATE").param(id).query(UUID.class).optional()
            .orElseThrow(() -> ApiProblem.notFound("Bilaget"));
    }

    private View view(UUID id) {
        var lines = jdbc.sql("""
            SELECT description, account_number, gross, vat_rate, vat_amount, foreign_service FROM voucher_lines
            WHERE voucher_id = ? ORDER BY position
            """).param(id).query((rs, row) -> new VoucherAmounts.Input(rs.getString("description"),
                rs.getString("account_number"), rs.getBigDecimal("gross"), rs.getInt("vat_rate"), rs.getBigDecimal("vat_amount"),
                rs.getBoolean("foreign_service"))).list();
        return jdbc.sql(SELECT + " WHERE v.id = ?").param(id)
            .query((rs, row) -> new View(summary(rs), rs.getString("bank_account"), rs.getString("kid"),
                rs.getBoolean("paid_at_purchase"), rs.getInt("version"), lines,
                rs.getObject("journal_id") == null ? readings.read(rs.getString("reading")) : null,
                rs.getBigDecimal("exchange_rate"), rs.getObject("exchange_date", LocalDate.class)))
            .optional().orElseThrow(() -> ApiProblem.notFound("Bilaget"));
    }

    private Summary summary(ResultSet rs) throws SQLException {
        var posted = rs.getObject("journal_id") != null;
        var invoiceDate = rs.getObject("invoice_date", LocalDate.class);
        var paid = rs.getBoolean("paid_at_purchase") && posted ? invoiceDate : rs.getObject("payment_date", LocalDate.class);
        var status = rs.getObject("reversal_id") != null ? "REVERSED" : !posted
            ? (rs.getObject("rejected_at") != null ? "REJECTED" : rs.getObject("set_aside_at") != null ? "OTHER" : "DRAFT") : paid != null ? "PAID" : "POSTED";
        var number = posted ? "%d-%d".formatted(rs.getInt("fiscal_year"), rs.getInt("entry_number")) : null;
        var kind = rs.getString("kind") == null ? null : VoucherKind.valueOf(rs.getString("kind"));
        var original = rs.getObject("original_id", UUID.class);
        return new Summary(rs.getObject("id", UUID.class), rs.getString("filename"), rs.getString("content_type"),
            rs.getObject("supplier_id", UUID.class), rs.getString("display_supplier"), rs.getString("invoice_number"),
            invoiceDate, rs.getObject("due_date", LocalDate.class), rs.getBigDecimal("gross_total"), status, number, paid,
            rs.getString("source"), rs.getString("received_from"),
            rs.getObject("created_at", java.time.OffsetDateTime.class).toInstant(),
            java.util.Optional.ofNullable(rs.getObject("rejected_at", java.time.OffsetDateTime.class)).map(java.time.OffsetDateTime::toInstant).orElse(null),
            rs.getString("reject_reason"), kind == VoucherKind.OTHER, original != null, kind, posted ? null : values(readings.read(rs.getString("reading"))),
            original, java.util.Optional.ofNullable(rs.getObject("set_aside_at", java.time.OffsetDateTime.class))
                .map(t -> t.plusDays(30).toInstant()).orElse(null), rs.getString("currency"), rs.getBigDecimal("foreign_total"));
    }

    private static ReadValues values(VoucherSuggestion read) {
        return read == null ? null : new ReadValues(read.value("supplierName"), read.value("invoiceNumber"), read.value("invoiceDate"),
            read.value("dueDate"), read.value("grossTotal"), read.value("currency"), read.value("foreignTotal"));
    }

    private List<Account> expenseAccounts() {
        return jdbc.sql("SELECT number, name FROM accounts WHERE type = 'EXPENSE' AND number <> '8160' ORDER BY number")
            .query((rs, row) -> new Account(rs.getString("number"), rs.getString("name"))).list();
    }

    private <T> T inCompany(Function<UUID, T> action) {
        return context.withApprovedCompany(company -> {
            if (!features.enabled("bilag") || !features.enabled("leverandorer") || !features.enabled("regnskap")) {
                throw ApiProblem.featureOff();
            }
            return action.apply(company);
        });
    }

    private void record(String type, UUID company, UUID id) {
        audit.record(AuditEvent.of(type).company(company).actor(CurrentUsers.current().map(u -> u.id()).orElse(null))
            .detail("voucherId", id.toString()));
    }

    private void validateDates(LocalDate invoice, LocalDate due) {
        if (invoice != null) {
            actionDate(invoice, null);
        }
        if (due != null && (due.getYear() > 2100 || due.getYear() < 2000 || (invoice != null && due.isBefore(invoice)))) {
            throw ApiProblem.invalid("INVALID_DUE_DATE", "Forfallsdato må være på eller etter bilagsdato.");
        }
    }

    private LocalDate actionDate(LocalDate date, LocalDate earliest) {
        var today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Europe/Oslo"));
        if (date == null || date.getYear() < 2000 || date.getYear() > 2100 || date.isAfter(today)
            || (earliest != null && date.isBefore(earliest))) {
            throw ApiProblem.invalid("INVALID_DATE", "Oppgi en gyldig dato frem til i dag, på eller etter bilagsdato.");
        }
        return date;
    }

    static String text(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var result = value.strip();
        if (result.length() > max) {
            throw ApiProblem.invalid("TOO_LONG", "Teksten kan ha maks " + max + " tegn.");
        }
        return result;
    }

    private static String digits(String value, String pattern, String code, String message) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var normalized = value.replaceAll("[\\s.\u00a0]", "");
        if (!normalized.matches(pattern)) {
            throw ApiProblem.invalid(code, message);
        }
        return normalized;
    }

    private static String description(String type, String name, String reference) {
        var value = type + " " + name + (reference == null ? "" : " · " + reference);
        return value.substring(0, Math.min(value.length(), 300));
    }
}
