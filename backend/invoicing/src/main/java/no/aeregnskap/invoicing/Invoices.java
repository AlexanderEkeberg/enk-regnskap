package no.aeregnskap.invoicing;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.accounting.Ledger;
import no.aeregnskap.accounting.PostedEntry;
import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.customers.CustomerDirectory;
import no.aeregnskap.customers.CustomerInfo;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.outbox.Outbox;
import no.aeregnskap.platform.web.ApiProblem;
import no.aeregnskap.services.ServiceCatalog;
import no.aeregnskap.services.ServiceInfo;
import no.aeregnskap.shared.VatCode;

@Service
class Invoices {

    static final String FEATURE = "fakturering";
    static final ZoneId OSLO = ZoneId.of("Europe/Oslo");
    static final String ISSUED_EVENT = "invoice.issued";
    private static final int MAX_LINES = 200;
    /** Selgerens opplysninger kopieres til fakturaen ved utstedelse. Verdiene: {@code Sellers.Seller#columnValues()}. */
    static final String SELLER_COLUMNS = "seller_name = ?, seller_org_number = ?, seller_vat_registered = ?, seller_address = ?,"
        + " seller_bank_account = ?, seller_email = ?, seller_phone = ?, seller_address_line = ?, seller_postal_code = ?,"
        + " seller_city = ?, seller_business_registered = ?, seller_logo_document_id = ?, seller_accent_color = ?,"
        + " seller_letterhead_document_id = ?, seller_pdf_template = ?, seller_pdf_font = ?, seller_logo_right = ?,"
        + " seller_margin_top = ?, seller_margin_bottom = ?, seller_margin_left = ?, seller_margin_right = ?,"
        + " seller_swift = ?, seller_our_reference = ?";
    /**
     * Sum av utstedte kreditnotaer for fakturaen i (kolonnen «credited»), og betalinger som ikke er angret
     * (kolonnene «paid» og «paid_on»)
     */
    static final String CREDITED = """
        LEFT JOIN LATERAL (SELECT coalesce(sum(x.total), 0) AS credited FROM invoices x
                           WHERE x.credits_invoice_id = i.id AND x.status = 'ISSUED') cr ON true
        LEFT JOIN LATERAL (SELECT coalesce(sum(p.amount), 0) AS paid, max(p.paid_on) AS paid_on FROM invoice_payments p
                           WHERE p.invoice_id = i.id AND p.kind = 'PAYMENT'
                             AND NOT EXISTS (SELECT 1 FROM invoice_payments r WHERE r.reverses_id = p.id)) pd ON true
        """;
    /** Utstedt faktura som ikke er betalt eller kreditert fullt, med forfall før i dag (norsk tid) */
    static final String OVERDUE = "(i.kind = 'INVOICE' AND i.status = 'ISSUED' AND i.total > cr.credited + pd.paid"
        + " AND i.due_date < (now() AT TIME ZONE 'Europe/Oslo')::date) AS overdue\n";
    private static final java.util.Set<String> UNITS = java.util.Set.of("time", "stk", "km", "måned", "dag");

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final FeatureService features;
    private final CustomerDirectory customers;
    private final ServiceCatalog services;
    private final Ledger ledger;
    private final Outbox outbox;
    private final Sellers sellers;

    Invoices(CompanyContext context, JdbcClient jdbc, AuditLog audit, FeatureService features, CustomerDirectory customers,
             ServiceCatalog services, Ledger ledger, Outbox outbox, Sellers sellers) {
        this.sellers = sellers;
        this.context = context;
        this.jdbc = jdbc;
        this.audit = audit;
        this.features = features;
        this.customers = customers;
        this.services = services;
        this.ledger = ledger;
        this.outbox = outbox;
    }

    // ---------- Typer i API-et ----------

    /** Antall og pris kommer som tekst (f.eks. «1,5» og «620») så de aldri går via flyttall. */
    record LineRequest(UUID serviceId, String description, String quantity, String unit, String unitPrice, String vatCode,
                       String discountPercent) {
    }

    /** @param deliveryPlace hvor tjenesten ble levert; tomt betyr kundens adresse */
    record DraftRequest(UUID requestId, UUID customerId, LocalDate issueDate, LocalDate dueDate, LocalDate deliveryDate,
                        String deliveryPlace, String delivery,
                        String buyerReference, String note, List<LineRequest> lines, Integer version) {
    }

    record IssueRequest(Integer version) {
    }

    /** @param remainingQuantity det som ennå ikke er kreditert (bare for utstedte fakturaer) */
    record LineView(UUID id, int lineNumber, UUID serviceId, String description, BigDecimal quantity, String unit,
                    BigDecimal unitPrice, String vatCode, String vatLabel, BigDecimal netAmount, BigDecimal vatAmount,
                    BigDecimal remainingQuantity, BigDecimal discountPercent) {
    }

    record CreditNoteRef(UUID id, String number, LocalDate issueDate, BigDecimal total) {
    }

    record VatSummary(String vatCode, String label, BigDecimal base, BigDecimal vat) {
    }

    record InvoiceView(UUID id, String kind, String status, String number, UUID creditsInvoiceId, String creditsNumber,
                       String creditReason, List<CreditNoteRef> creditNotes, BigDecimal creditedTotal, UUID customerId, String customerName,
                       String customerOrgNumber, String customerEmail, String customerAddress, LocalDate issueDate,
                       LocalDate dueDate, LocalDate deliveryDate, String deliveryPlace, String delivery, String buyerReference, String note, BigDecimal subtotal,
                       BigDecimal vatTotal, BigDecimal total, List<LineView> lines, List<VatSummary> vat,
                       String deliveryStatus, String journalReference, Instant issuedAt, boolean overdue, int version,
                       Sending sending, BigDecimal paidTotal, LocalDate paidOn) {
    }

    /** Sendingen av en utstedt faktura, med hvert forsøk. {@code null} for utkast. */
    record Sending(String channel, String status, int attempts, String lastError, Instant nextAttemptAt, Instant sentAt,
                   String transportReference, List<SendAttempt> history, String confirmation, Instant confirmationAt,
                   String confirmationError) {
    }

    record SendAttempt(String outcome, String transportReference, String error, Instant at) {
    }

    record InvoiceSummary(UUID id, String kind, String status, String number, UUID customerId, String customerName,
                          LocalDate issueDate, LocalDate dueDate, BigDecimal total, BigDecimal creditedTotal,
                          String delivery, String deliveryStatus, boolean overdue, BigDecimal paidTotal, LocalDate paidOn) {
    }

    private record ValidLine(UUID serviceId, String description, BigDecimal quantity, String unit, BigDecimal unitPrice,
                             VatCode vat, BigDecimal net, BigDecimal vatAmount, BigDecimal discount) {
    }

    // ---------- Lesing ----------

    List<InvoiceSummary> list() {
        return inCompany(companyId -> jdbc.sql("""
                SELECT i.id, i.kind, i.status, i.fiscal_year, i.invoice_number, i.customer_id,
                       coalesce(i.customer_name, c.name) AS customer_name, i.issue_date, i.due_date, i.total,
                       i.delivery, CASE WHEN d.status = 'SENT' AND d.confirmation = 'DELIVERED' THEN 'DELIVERED'
                            WHEN d.status = 'SENT' AND d.confirmation = 'FAILED' THEN 'NOT_DELIVERED'
                            WHEN d.status = 'SENT' AND d.confirmation = 'PENDING' THEN 'AWAITING_RECEIPT'
                            ELSE d.status END AS delivery_status, cr.credited, pd.paid, pd.paid_on, """ + OVERDUE + """
                FROM invoices i
                JOIN customers c ON c.id = i.customer_id
                LEFT JOIN invoice_deliveries d ON d.invoice_id = i.id
                """ + CREDITED + """
                ORDER BY i.status = 'DRAFT' DESC, i.issued_at DESC NULLS LAST, i.created_at DESC
                """).query((rs, n) -> new InvoiceSummary(rs.getObject("id", UUID.class), rs.getString("kind"),
                    rs.getString("status"), number(rs), rs.getObject("customer_id", UUID.class), rs.getString("customer_name"),
                    rs.getObject("issue_date", LocalDate.class), rs.getObject("due_date", LocalDate.class),
                    rs.getBigDecimal("total"), rs.getBigDecimal("credited"), rs.getString("delivery"),
                    rs.getString("delivery_status"), rs.getBoolean("overdue"), rs.getBigDecimal("paid"),
                    rs.getObject("paid_on", LocalDate.class))).list());
    }

    InvoiceView get(UUID id) {
        return inCompany(companyId -> view(id));
    }

    // ---------- Utkast ----------

    InvoiceView createDraft(DraftRequest request) {
        return inCompany(companyId -> {
            if (request.requestId() != null) {
                Optional<UUID> existing = jdbc.sql("SELECT id FROM invoices WHERE request_id = ?")
                    .param(request.requestId()).query(UUID.class).optional();
                if (existing.isPresent()) {
                    return view(existing.get());
                }
            }
            CustomerInfo customer = customer(request.customerId());
            List<ValidLine> lines = lines(request.lines(), sellers.vatRegistered());
            LocalDate issueDate = request.issueDate() == null ? LocalDate.now(OSLO) : request.issueDate();
            LocalDate dueDate = request.dueDate() == null ? issueDate.plusDays(customer.paymentTermsDays()) : request.dueDate();
            String delivery = delivery(request.delivery(), customer);
            checkDates(issueDate, dueDate);
            checkDeliveryDate(issueDate, request.deliveryDate());
            Optional<UUID> created = jdbc.sql("""
                INSERT INTO invoices (company_id, request_id, customer_id, issue_date, due_date, delivery_date, delivery,
                                      buyer_reference, note, delivery_place)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (company_id, request_id) DO NOTHING
                RETURNING id
                """).params(companyId, request.requestId(), customer.id(), issueDate, dueDate, request.deliveryDate(), delivery,
                    text(request.buyerReference(), 100, "INVALID_REFERENCE", "Referansen kan ha maks 100 tegn."),
                    text(request.note(), 1000, "INVALID_NOTE", "Merknaden kan ha maks 1000 tegn."),
                    text(request.deliveryPlace(), 120, "INVALID_DELIVERY_PLACE", "Leveringsstedet kan ha maks 120 tegn."))
                .query(UUID.class).optional();
            if (created.isEmpty()) {
                // Samme forespørsel kom samtidig fra et dobbeltklikk
                return view(jdbc.sql("SELECT id FROM invoices WHERE request_id = ?").param(request.requestId())
                    .query(UUID.class).single());
            }
            UUID id = created.get();
            writeLines(companyId, id, lines);
            record("INVOICE_DRAFT_CREATED", companyId, id, null);
            return view(id);
        });
    }

    InvoiceView updateDraft(UUID id, DraftRequest request) {
        if (request.version() == null) {
            throw ApiProblem.invalid("VERSION_REQUIRED", "Mangler versjon. Last siden på nytt.");
        }
        return inCompany(companyId -> {
            CustomerInfo customer = customer(request.customerId());
            List<ValidLine> lines = lines(request.lines(), sellers.vatRegistered());
            LocalDate issueDate = request.issueDate() == null ? LocalDate.now(OSLO) : request.issueDate();
            LocalDate dueDate = request.dueDate() == null ? issueDate.plusDays(customer.paymentTermsDays()) : request.dueDate();
            checkDates(issueDate, dueDate);
            checkDeliveryDate(issueDate, request.deliveryDate());
            int changed = jdbc.sql("""
                UPDATE invoices SET customer_id = ?, issue_date = ?, due_date = ?, delivery_date = ?, delivery = ?, buyer_reference = ?,
                       note = ?, delivery_place = ?, updated_at = now(), version = version + 1
                WHERE id = ? AND version = ? AND status = 'DRAFT' AND kind = 'INVOICE'
                """).params(customer.id(), issueDate, dueDate, request.deliveryDate(), delivery(request.delivery(), customer),
                    text(request.buyerReference(), 100, "INVALID_REFERENCE", "Referansen kan ha maks 100 tegn."),
                    text(request.note(), 1000, "INVALID_NOTE", "Merknaden kan ha maks 1000 tegn."),
                    text(request.deliveryPlace(), 120, "INVALID_DELIVERY_PLACE", "Leveringsstedet kan ha maks 120 tegn."), id, request.version())
                .update();
            if (changed == 0) {
                throw notChanged(id);
            }
            jdbc.sql("DELETE FROM invoice_lines WHERE invoice_id = ?").param(id).update();
            writeLines(companyId, id, lines);
            record("INVOICE_DRAFT_UPDATED", companyId, id, null);
            return view(id);
        });
    }

    void deleteDraft(UUID id) {
        inCompany(companyId -> {
            if (jdbc.sql("DELETE FROM invoices WHERE id = ? AND status = 'DRAFT'").param(id).update() == 0) {
                throw notChanged(id);
            }
            record("INVOICE_DRAFT_DELETED", companyId, id, null);
            return null;
        });
    }

    // ---------- Utstedelse ----------

    /**
     * Utsteder et utkast i én transaksjon: nummer uten hull, bokføring, sending i kø og revisjonsspor.
     * Er fakturaen allerede utstedt (dobbeltklikk, nytt forsøk), returneres den uendret.
     */
    InvoiceView issue(UUID id, IssueRequest request) {
        return inCompany(companyId -> {
            var row = jdbc.sql("SELECT kind, status, version FROM invoices WHERE id = ? FOR UPDATE").param(id)
                .query().listOfRows();
            if (row.isEmpty()) {
                throw ApiProblem.notFound("Fakturaen");
            }
            if ("ISSUED".equals(row.get(0).get("status"))) {
                return view(id);
            }
            if (!"INVOICE".equals(row.get(0).get("kind"))) {
                throw ApiProblem.notFound("Fakturaen");
            }
            if (request != null && request.version() != null && !request.version().equals(row.get(0).get("version"))) {
                throw ApiProblem.conflict("STALE_VERSION", "Fakturaen er endret et annet sted. Last siden på nytt.");
            }
            InvoiceView draft = view(id);
            if (draft.lines().isEmpty()) {
                throw ApiProblem.invalid("NO_LINES", "Fakturaen må ha minst én linje.");
            }
            if (draft.total().signum() <= 0) {
                throw ApiProblem.invalid("ZERO_TOTAL", "Fakturaen må ha et beløp større enn null.");
            }
            if (draft.issueDate().isAfter(LocalDate.now(OSLO))) {
                throw ApiProblem.invalid("FUTURE_DATE", "Fakturadatoen kan ikke være frem i tid når fakturaen utstedes.");
            }
            Sellers.Seller seller = sellers.require();
            if (!seller.vatRegistered() && draft.lines().stream().anyMatch(l -> !VatCode.EXEMPT.code().equals(l.vatCode()))) {
                throw notVatRegistered();
            }
            CustomerInfo customer = customer(draft.customerId());
            if ("EHF".equals(draft.delivery()) && customer.orgNumber() == null) {
                throw ApiProblem.invalid("EHF_NEEDS_ORG_NUMBER", "Kunden må ha organisasjonsnummer for å få EHF.");
            }
            // Peppol krever kjøperreferanse eller ordrereferanse (PEPPOL-EN16931-R003)
            if ("EHF".equals(draft.delivery()) && (draft.buyerReference() == null || draft.buyerReference().isBlank())) {
                throw ApiProblem.invalid("EHF_NEEDS_BUYER_REFERENCE",
                    "EHF krever kjøperreferanse. Spør kunden hva som skal stå (ofte navn, ressursnummer eller bestillingsnummer).");
            }
            if ("EMAIL".equals(draft.delivery()) && customer.email() == null) {
                throw ApiProblem.invalid("EMAIL_REQUIRED", "Kunden må ha e-postadresse for å få faktura på e-post.");
            }
            int year = draft.issueDate().getYear();
            int number = nextNumber(companyId, "INVOICE", year);
            String display = display("INVOICE", year, number);

            PostedEntry entry = ledger.post(journal(id, "Faktura " + display + " " + customer.name(), "INVOICE",
                customer.id(), draft.issueDate(), draft.lines(), draft.total(), false));
            jdbc.sql("""
                UPDATE invoices SET status = 'ISSUED', fiscal_year = ?, invoice_number = ?, journal_entry_id = ?,
                       customer_name = ?, customer_org_number = ?, customer_email = ?, customer_address = ?,
                       customer_address_line = ?, customer_postal_code = ?, customer_city = ?,
                       delivery_date = coalesce(delivery_date, issue_date), """ + SELLER_COLUMNS + """
                       , issued_at = now(), issued_by = ?, updated_at = now(), version = version + 1
                WHERE id = ? AND status = 'DRAFT'
                """).params(concat(List.of(year, number, entry.id()),
                    java.util.Arrays.asList(customer.name(), customer.orgNumber(), customer.email(), address(customer),
                        blankToNull(customer.addressLine()), blankToNull(customer.postalCode()), blankToNull(customer.city())),
                    seller.columnValues(), java.util.Arrays.asList(actor(), id))).update();
            jdbc.sql("INSERT INTO invoice_deliveries (invoice_id, company_id, channel) VALUES (?, ?, ?)")
                .params(id, companyId, draft.delivery()).update();
            outbox.publish(ISSUED_EVENT, id.toString(), companyId, "{\"invoiceId\":\"" + id + "\"}");
            record("INVOICE_ISSUED", companyId, id, Map.of("number", display, "journalEntry", entry.reference()));
            return view(id);
        });
    }

    /** Neste nummer i serien (faktura eller kreditnota) for året. Raden låses til transaksjonen er ferdig. */
    int nextNumber(UUID companyId, String kind, int year) {
        return jdbc.sql("""
            INSERT INTO invoice_sequences (company_id, kind, fiscal_year, next_number) VALUES (?, ?, ?, 2)
            ON CONFLICT (company_id, kind, fiscal_year) DO UPDATE SET next_number = invoice_sequences.next_number + 1
            RETURNING next_number - 1
            """).params(companyId, kind, year).query(Integer.class).single();
    }

    /**
     * Faktura: debet 1500 for hele beløpet; kredit salgskonto og utgående MVA per MVA-kode.
     * Kreditnota ({@code reverse}): samme linjer med debet og kredit byttet om.
     */
    static JournalDraft journal(UUID sourceId, String description, String sourceType, UUID customerId, LocalDate date,
                                List<LineView> invoiceLines, BigDecimal total, boolean reverse) {
        String text = description;
        if (text.length() > 300) {
            text = text.substring(0, 300);
        }
        Map<VatCode, BigDecimal[]> byCode = new TreeMap<>();
        for (LineView line : invoiceLines) {
            VatCode code = VatCode.fromCode(line.vatCode()).orElseThrow();
            BigDecimal[] sums = byCode.computeIfAbsent(code, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            sums[0] = sums[0].add(line.netAmount());
            sums[1] = sums[1].add(line.vatAmount());
        }
        List<JournalDraft.Line> lines = new ArrayList<>();
        lines.add(side(!reverse, "1500", total, "Kundefordring").customer(customerId));
        for (var e : byCode.entrySet()) {
            VatCode code = e.getKey();
            if (e.getValue()[0].signum() > 0) {
                lines.add(side(reverse, code.revenueAccount(), e.getValue()[0], "Salg " + code.label().toLowerCase())
                    .vat(code.code()).customer(customerId));
            }
            if (e.getValue()[1].signum() > 0) {
                lines.add(side(reverse, code.outputVatAccount().orElseThrow(), e.getValue()[1],
                    "Utgående MVA " + code.label().toLowerCase()).vat(code.code()));
            }
        }
        return new JournalDraft(date, text, sourceType, sourceId, lines);
    }

    private static JournalDraft.Line side(boolean debit, String account, BigDecimal amount, String text) {
        return debit ? JournalDraft.Line.debit(account, amount, text) : JournalDraft.Line.credit(account, amount, text);
    }

    // ---------- Hjelpere ----------

    InvoiceView view(UUID id) {
        record Head(String kind, String status, String number, UUID creditsInvoiceId, String creditReason,
                    java.math.BigDecimal credited, UUID customerId, String name, String org, String email, String address,
                    LocalDate issueDate, LocalDate dueDate, LocalDate deliveryDate, String deliveryPlace, String delivery, String reference, String note,
                    String deliveryStatus, String journal, Instant issuedAt, boolean overdue, int version,
                    BigDecimal paid, LocalDate paidOn) {
        }
        Head h = jdbc.sql("""
            SELECT i.*, coalesce(i.customer_name, c.name) AS shown_name,
                   coalesce(i.customer_org_number, c.org_number) AS shown_org,
                   coalesce(i.customer_email, c.email) AS shown_email,
                   coalesce(i.customer_address, concat_ws(', ', c.address_line, nullif(concat_ws(' ', c.postal_code, c.city), ''))) AS shown_address,
                   CASE WHEN d.status = 'SENT' AND d.confirmation = 'DELIVERED' THEN 'DELIVERED'
                            WHEN d.status = 'SENT' AND d.confirmation = 'FAILED' THEN 'NOT_DELIVERED'
                            WHEN d.status = 'SENT' AND d.confirmation = 'PENDING' THEN 'AWAITING_RECEIPT'
                            ELSE d.status END AS delivery_status, e.fiscal_year AS entry_year, e.entry_number, cr.credited,
                   pd.paid, pd.paid_on, """ + OVERDUE + """
            FROM invoices i
            JOIN customers c ON c.id = i.customer_id
            LEFT JOIN invoice_deliveries d ON d.invoice_id = i.id
            LEFT JOIN journal_entries e ON e.id = i.journal_entry_id
            """ + CREDITED + """
            WHERE i.id = ?
            """).param(id).query((rs, n) -> new Head(rs.getString("kind"), rs.getString("status"), number(rs),
                rs.getObject("credits_invoice_id", UUID.class), rs.getString("credit_reason"), rs.getBigDecimal("credited"),
                rs.getObject("customer_id", UUID.class), rs.getString("shown_name"), rs.getString("shown_org"),
                rs.getString("shown_email"), emptyToNull(rs.getString("shown_address")),
                rs.getObject("issue_date", LocalDate.class), rs.getObject("due_date", LocalDate.class),
                rs.getObject("delivery_date", LocalDate.class), rs.getString("delivery_place"),
                rs.getString("delivery"), rs.getString("buyer_reference"), rs.getString("note"),
                rs.getString("delivery_status"),
                rs.getObject("entry_number") == null ? null : rs.getInt("entry_year") + "-" + rs.getInt("entry_number"),
                Optional.ofNullable(rs.getObject("issued_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant).orElse(null),
                rs.getBoolean("overdue"), rs.getInt("version"), rs.getBigDecimal("paid"), rs.getObject("paid_on", LocalDate.class)))
            .optional().orElseThrow(() -> ApiProblem.notFound("Fakturaen"));
        List<LineView> lines = jdbc.sql("""
            SELECT l.id, l.line_number, l.service_id, l.description, l.quantity, l.unit, l.unit_price, l.vat_code,
                   l.net_amount, l.vat_amount, l.discount_percent,
                   l.quantity - coalesce((SELECT sum(c.quantity) FROM invoice_lines c JOIN invoices ci ON ci.id = c.invoice_id
                                          WHERE c.credits_line_id = l.id AND ci.status = 'ISSUED'), 0) AS remaining
            FROM invoice_lines l WHERE l.invoice_id = ? ORDER BY l.line_number
            """).param(id).query((rs, n) -> {
                VatCode code = VatCode.fromCode(rs.getString("vat_code")).orElseThrow();
                return new LineView(rs.getObject("id", UUID.class), rs.getInt("line_number"), rs.getObject("service_id", UUID.class),
                    rs.getString("description"), rs.getBigDecimal("quantity").stripTrailingZeros(), rs.getString("unit"),
                    rs.getBigDecimal("unit_price"), code.code(), code.label(), rs.getBigDecimal("net_amount"),
                    rs.getBigDecimal("vat_amount"), rs.getBigDecimal("remaining").stripTrailingZeros(),
                    rs.getBigDecimal("discount_percent").stripTrailingZeros());
            }).list();
        List<CreditNoteRef> creditNotes = jdbc.sql("""
            SELECT id, kind, fiscal_year, invoice_number, issue_date, total FROM invoices
            WHERE credits_invoice_id = ? AND status = 'ISSUED' ORDER BY invoice_number""").param(id)
            .query((rs, n) -> new CreditNoteRef(rs.getObject("id", UUID.class), number(rs),
                rs.getObject("issue_date", LocalDate.class), rs.getBigDecimal("total"))).list();
        String creditsNumber = h.creditsInvoiceId() == null ? null : jdbc.sql(
                "SELECT kind, fiscal_year, invoice_number FROM invoices WHERE id = ?").param(h.creditsInvoiceId())
            .query((rs, n) -> number(rs)).single();
        Map<VatCode, VatSummary> vat = new TreeMap<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal vatTotal = BigDecimal.ZERO;
        for (LineView l : lines) {
            VatCode code = VatCode.fromCode(l.vatCode()).orElseThrow();
            VatSummary prev = vat.getOrDefault(code, new VatSummary(code.code(), code.label(), BigDecimal.ZERO, BigDecimal.ZERO));
            vat.put(code, new VatSummary(code.code(), code.label(), prev.base().add(l.netAmount()), prev.vat().add(l.vatAmount())));
            subtotal = subtotal.add(l.netAmount());
            vatTotal = vatTotal.add(l.vatAmount());
        }
        return new InvoiceView(id, h.kind(), h.status(), h.number(), h.creditsInvoiceId(), creditsNumber, h.creditReason(),
            creditNotes, h.credited(), h.customerId(), h.name(), h.org(), h.email(), h.address(),
            h.issueDate(), h.dueDate(), h.deliveryDate(), h.deliveryPlace(), h.delivery(), h.reference(), h.note(), subtotal, vatTotal, subtotal.add(vatTotal),
            lines, List.copyOf(vat.values()), h.deliveryStatus(), h.journal(), h.issuedAt(), h.overdue(), h.version(),
            sending(id), h.paid(), h.paidOn());
    }

    private Sending sending(UUID id) {
        List<SendAttempt> history = jdbc.sql("""
            SELECT outcome, transport_ref, error, attempted_at FROM invoice_delivery_attempts
            WHERE invoice_id = ? ORDER BY id""").param(id)
            .query((rs, n) -> new SendAttempt(rs.getString("outcome"), rs.getString("transport_ref"), rs.getString("error"),
                instant(rs, "attempted_at"))).list();
        return jdbc.sql("SELECT * FROM invoice_deliveries WHERE invoice_id = ?").param(id)
            .query((rs, n) -> new Sending(rs.getString("channel"), rs.getString("status"), rs.getInt("attempts"),
                rs.getString("last_error"), instant(rs, "next_attempt_at"), instant(rs, "sent_at"),
                rs.getString("transport_ref"), history, rs.getString("confirmation"), instant(rs, "confirmation_at"),
                rs.getString("confirmation_error"))).optional().orElse(null);
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    /**
     * Ny sending etter feil, eller når fakturaen ble merket «Send selv». Den samme EHF-filen brukes igjen.
     */
    InvoiceView resend(UUID id) {
        return inCompany(companyId -> {
            var rows = jdbc.sql("SELECT status FROM invoice_deliveries WHERE invoice_id = ? FOR UPDATE").param(id)
                .query(String.class).list();
            if (rows.isEmpty()) {
                throw ApiProblem.notFound("Fakturaen");
            }
            if (!"FAILED".equals(rows.get(0)) && !"MANUAL".equals(rows.get(0))) {
                throw ApiProblem.conflict("NOT_RESENDABLE", "Fakturaen er sendt eller står allerede i kø.");
            }
            jdbc.sql("""
                UPDATE invoice_deliveries SET status = 'QUEUED', next_attempt_at = NULL, updated_at = now()
                WHERE invoice_id = ?""").param(id).update();
            outbox.publish(ISSUED_EVENT, id.toString(), companyId, "{\"invoiceId\":\"" + id + "\"}");
            record("INVOICE_RESEND_REQUESTED", companyId, id, null);
            return view(id);
        });
    }

    private void writeLines(UUID companyId, UUID invoiceId, List<ValidLine> lines) {
        int no = 1;
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal vatTotal = BigDecimal.ZERO;
        for (ValidLine l : lines) {
            jdbc.sql("""
                INSERT INTO invoice_lines (invoice_id, company_id, line_number, service_id, description, quantity, unit,
                                           unit_price, vat_code, net_amount, vat_amount, discount_percent)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(invoiceId, companyId, no++, l.serviceId(), l.description(), l.quantity(), l.unit(),
                    l.unitPrice(), l.vat().code(), l.net(), l.vatAmount(), l.discount()).update();
            subtotal = subtotal.add(l.net());
            vatTotal = vatTotal.add(l.vatAmount());
        }
        jdbc.sql("UPDATE invoices SET subtotal = ?, vat_total = ?, total = ? WHERE id = ?")
            .params(subtotal, vatTotal, subtotal.add(vatTotal), invoiceId).update();
    }

    private List<ValidLine> lines(List<LineRequest> requests, boolean vatRegistered) {
        List<LineRequest> list = requests == null ? List.of() : requests;
        if (list.size() > MAX_LINES) {
            throw ApiProblem.invalid("TOO_MANY_LINES", "En faktura kan ha maks " + MAX_LINES + " linjer.");
        }
        List<ValidLine> valid = new ArrayList<>();
        for (LineRequest r : list) {
            if (r == null) {
                continue;
            }
            ServiceInfo service = null;
            if (r.serviceId() != null) {
                service = services.find(r.serviceId()).filter(s -> !s.archived())
                    .orElseThrow(() -> ApiProblem.invalid("INVALID_SERVICE", "Tjenesten finnes ikke eller er arkivert."));
            }
            String description = blank(r.description()) ? (service == null ? null : service.name()) : r.description().strip();
            if (description == null || description.length() > 300) {
                throw ApiProblem.invalid("INVALID_DESCRIPTION", "Hver linje må ha en beskrivelse på maks 300 tegn.");
            }
            String unit = blank(r.unit()) ? (service == null ? "stk" : service.unit()) : r.unit().strip();
            if (!UNITS.contains(unit)) {
                throw ApiProblem.invalid("INVALID_UNIT", "Ugyldig enhet.");
            }
            BigDecimal quantity = decimal(r.quantity(), 3, "INVALID_QUANTITY", "Antall må være et tall større enn null, med maks tre desimaler.");
            if (quantity == null || quantity.signum() <= 0 || quantity.compareTo(new BigDecimal("1000000")) > 0) {
                throw ApiProblem.invalid("INVALID_QUANTITY", "Antall må være et tall større enn null, med maks tre desimaler.");
            }
            BigDecimal price = blank(r.unitPrice()) && service != null ? service.unitPrice()
                : decimal(r.unitPrice(), 2, "INVALID_PRICE", "Pris må være et beløp med maks to desimaler.");
            if (price == null || price.compareTo(new BigDecimal("10000000")) > 0) {
                throw ApiProblem.invalid("INVALID_PRICE", "Pris må være et beløp med maks to desimaler.");
            }
            String vatRaw = blank(r.vatCode()) ? (service == null ? null : service.vatCode()) : r.vatCode().strip();
            VatCode vat = VatCode.fromCode(vatRaw)
                .orElseThrow(() -> ApiProblem.invalid("INVALID_VAT_CODE", "Velg MVA for hver linje."));
            if (!vatRegistered && vat != VatCode.EXEMPT) {
                throw notVatRegistered();
            }
            BigDecimal discount = decimal(r.discountPercent(), 2, "INVALID_DISCOUNT", "Rabatt er en prosent fra 0 til 99,99.");
            if (discount == null) {
                discount = BigDecimal.ZERO;
            }
            if (discount.compareTo(new BigDecimal("100")) >= 0) {
                throw ApiProblem.invalid("INVALID_DISCOUNT", "Rabatt er en prosent fra 0 til 99,99.");
            }
            BigDecimal net = InvoiceMath.net(quantity, price, discount);
            valid.add(new ValidLine(service == null ? null : service.id(), description, quantity, unit, price, vat, net,
                InvoiceMath.vat(net, vat), discount));
        }
        return valid;
    }

    private static final Pattern DECIMAL = Pattern.compile("[0-9]{1,9}([.][0-9]+)?");

    /** «1 200,50» → 1200.50. Bare positive tall, aldri via flyttall. */
    static BigDecimal decimal(String raw, int maxScale, String code, String message) {
        if (raw == null) {
            return null;
        }
        String s = raw.replace(" ", "").replace(" ", "").replace(",", ".").strip();
        if (s.isEmpty()) {
            return null;
        }
        if (!DECIMAL.matcher(s).matches()) {
            throw ApiProblem.invalid(code, message);
        }
        BigDecimal value = new BigDecimal(s);
        if (value.scale() > maxScale) {
            BigDecimal stripped = value.stripTrailingZeros();
            if (stripped.scale() > maxScale) {
                throw ApiProblem.invalid(code, message);
            }
            value = stripped;
        }
        return value.setScale(Math.max(0, Math.min(maxScale, value.scale())));
    }

    private CustomerInfo customer(UUID id) {
        if (id == null) {
            throw ApiProblem.invalid("CUSTOMER_REQUIRED", "Velg en kunde.");
        }
        CustomerInfo c = customers.find(id).orElseThrow(() -> ApiProblem.invalid("INVALID_CUSTOMER", "Kunden finnes ikke."));
        if (c.archived()) {
            throw ApiProblem.invalid("CUSTOMER_ARCHIVED", "Kunden er arkivert.");
        }
        return c;
    }

    private static String delivery(String requested, CustomerInfo customer) {
        String d = blank(requested) ? customer.delivery() : requested.strip();
        if (!"EHF".equals(d) && !"EMAIL".equals(d)) {
            throw ApiProblem.invalid("INVALID_DELIVERY", "Velg EHF eller e-post.");
        }
        if ("EHF".equals(d) && customer.orgNumber() == null) {
            throw ApiProblem.invalid("EHF_NEEDS_ORG_NUMBER", "Kunden må ha organisasjonsnummer for å få EHF.");
        }
        return d;
    }

    static ApiProblem notVatRegistered() {
        return ApiProblem.invalid("NOT_VAT_REGISTERED", "Foretaket er ikke registrert i Merverdiavgiftsregisteret og kan ikke"
            + " legge MVA på fakturaen. Velg «Unntatt» på alle linjer.");
    }

    private static void checkDeliveryDate(LocalDate issue, LocalDate delivery) {
        if (delivery != null && (delivery.isAfter(issue.plusDays(365)) || delivery.isBefore(issue.minusDays(3 * 365)))) {
            throw ApiProblem.invalid("INVALID_DELIVERY_DATE", "Ugyldig leveringsdato.");
        }
    }

    private static void checkDates(LocalDate issue, LocalDate due) {
        if (due.isBefore(issue)) {
            throw ApiProblem.invalid("INVALID_DUE_DATE", "Forfallsdato kan ikke være før fakturadato.");
        }
        if (issue.getYear() < 2000 || due.isAfter(issue.plusDays(365))) {
            throw ApiProblem.invalid("INVALID_DATE", "Ugyldig dato.");
        }
    }

    private ApiProblem notChanged(UUID id) {
        String status = jdbc.sql("SELECT status FROM invoices WHERE id = ?").param(id).query(String.class).optional()
            .orElseThrow(() -> ApiProblem.notFound("Fakturaen"));
        return "ISSUED".equals(status)
            ? ApiProblem.conflict("INVOICE_ISSUED", "Fakturaen er utstedt og kan ikke endres. Bruk kreditnota for å rette den.")
            : ApiProblem.conflict("STALE_VERSION", "Fakturaen er endret et annet sted. Last siden på nytt.");
    }

    <T> T inCompany(Function<UUID, T> work) {
        return context.withApprovedCompany(companyId -> {
            if (!features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(companyId);
        });
    }

    void record(String type, UUID companyId, UUID invoiceId, Map<String, String> details) {
        AuditEvent event = AuditEvent.of(type).company(companyId).actor(actor()).detail("invoiceId", invoiceId.toString());
        if (details != null) {
            for (var d : details.entrySet()) {
                event = event.detail(d.getKey(), d.getValue());
            }
        }
        audit.record(event);
    }

    private static UUID actor() {
        return CurrentUsers.current().map(u -> u.id()).orElse(null);
    }

    /** Faktura «2026-001», kreditnota «K2026-001» (egen serie) */
    static String display(String kind, int year, int number) {
        return ("CREDIT_NOTE".equals(kind) ? "K" : "") + year + "-" + String.format("%03d", number);
    }

    static String number(ResultSet rs) throws SQLException {
        return rs.getObject("invoice_number") == null ? null
            : display(rs.getString("kind"), rs.getInt("fiscal_year"), rs.getInt("invoice_number"));
    }


    @SafeVarargs
    static List<Object> concat(List<? extends Object>... parts) {
        List<Object> all = new ArrayList<>();
        for (List<? extends Object> part : parts) {
            all.addAll(part);
        }
        return all;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String address(CustomerInfo c) {
        String city = String.join(" ", java.util.stream.Stream.of(c.postalCode(), c.city()).filter(s -> s != null && !s.isBlank()).toList());
        String all = String.join(", ", java.util.stream.Stream.of(c.addressLine(), city).filter(s -> s != null && !s.isBlank()).toList());
        return all.isEmpty() ? null : all;
    }

    private static String text(String raw, int max, String code, String message) {
        if (blank(raw)) {
            return null;
        }
        String s = raw.strip();
        if (s.length() > max) {
            throw ApiProblem.invalid(code, message);
        }
        return s;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String emptyToNull(String s) {
        return blank(s) ? null : s;
    }
}
