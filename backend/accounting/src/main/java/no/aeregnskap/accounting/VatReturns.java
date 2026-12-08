package no.aeregnskap.accounting;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

/**
 * MVA-meldingen per termin, bygget på hovedboken. Brukeren leverer selv hos Skatteetaten og markerer meldingen som levert her.
 *
 * <p>Regler fra Skatteetaten (github.com/Skatteetaten/mva-meldingen): beløp i hele kroner der øre kuttes på hver linje (R082),
 * summen er summen av linjene (R018), og en korrigert melding er en ny, komplett melding som erstatter den forrige.
 */
@Service
class VatReturns {

    static final String FEATURE = "mvamelding";
    /** Terminnummeret for årstermin */
    static final int WHOLE_YEAR = 0;
    private static final ZoneId OSLO = ZoneId.of("Europe/Oslo");
    /** Skatteetaten godtar minst 10 kroner avvik mellom grunnlag × sats og MVA, siden øre kuttes. */
    private static final BigDecimal TOLERANCE = BigDecimal.TEN;

    /** Kodene appen bokfører med. Rekkefølgen er den samme som i meldingen. */
    private enum Code {
        HIGH("3", "25", true), MEDIUM("31", "15", true), LOW("33", "12", true), ZERO("5", "0", true), EXEMPT("6", "0", true),
        IN_HIGH("1", "25", false), IN_MEDIUM("11", "15", false), IN_LOW("13", "12", false),
        /** Tjenester fra utlandet: MVA-en beregnes og trekkes fra med samme beløp */
        FOREIGN("86", "25", false);

        final String code;
        final BigDecimal rate;
        final boolean sale;

        Code(String code, String percent, boolean sale) {
            this.code = code;
            this.rate = new BigDecimal(percent).movePointLeft(2);
            this.sale = sale;
        }

        /** Om MVA-en legges til det som skal betales */
        boolean output() {
            return sale || this == FOREIGN;
        }

        /** Vises også når det ikke er noe på dem */
        boolean always() {
            return this == HIGH || this == ZERO || this == EXEMPT || this == IN_HIGH;
        }
    }

    enum Status {
        /** Terminen er ikke slutt */
        NOT_STARTED,
        /** Terminen var over før foretaket tok i bruk appen, og ingenting er bokført */
        OUTSIDE,
        /** Det er bilag som ikke er bokført */
        IN_PROGRESS, READY, OVERDUE, DELIVERED
    }

    record Posting(UUID entryId, String reference, LocalDate date, String description, String sourceType, UUID sourceId,
                   BigDecimal base, BigDecimal vat) {
    }

    /**
     * Grunnlag og MVA i hele kroner. Inngående MVA er positiv her og trekkes fra i summen.
     * MVA på kode 86 er den beregnede MVA-en. Den både legges til og trekkes fra.
     *
     * @param remarkRequired  om Skatteetaten krever en merknad fordi beløpet er negativt
     * @param suggestedRemark merknaden som passer når linjen har en kreditnota. Ellers må brukeren velge selv.
     */
    record Line(String code, boolean sale, BigDecimal base, BigDecimal vat, List<Posting> postings, boolean remarkRequired,
                VatMessage.Remark suggestedRemark) {
    }

    record Amounts(BigDecimal outputVat, BigDecimal inputVat, BigDecimal payable) {
    }

    record DeliveredLine(String code, BigDecimal base, BigDecimal vat) {
    }

    record Delivered(int version, LocalDate deliveredOn, String reference, Amounts amounts, List<DeliveredLine> lines) {
    }

    /** @param ledgerMatches om linjene med MVA-kode gir samme MVA som kontoene 270x og 271x */
    record Controls(List<UnpostedDocuments.Item> unposted, boolean ratesMatch, boolean ledgerMatches) {
    }

    /**
     * @param outstanding det som står igjen på 2740 for terminen. Positivt skal betales, negativt er til gode.
     * @param paidOn      siste betaling som ikke er angret
     */
    record Payment(BigDecimal outstanding, BigDecimal paid, LocalDate paidOn) {
    }

    /**
     * @param fingerprint avtrykk av tallene. Sendes tilbake ved levering, så det som lagres er det brukeren faktisk så.
     * @param changed     om tallene er andre enn i den siste leverte meldingen
     * @param late        det som er bokført i terminen etter siste levering
     */
    record Detail(int year, int term, LocalDate from, LocalDate to, LocalDate deadline, LocalDate today, Status status,
                  boolean vatRegistered, List<Line> lines, Amounts amounts, String fingerprint, Controls controls,
                  List<Delivered> delivered, boolean changed, List<Posting> late, Payment payment) {
    }

    record Term(int term, LocalDate from, LocalDate to, LocalDate deadline, Status status, LocalDate deliveredOn, boolean changed,
                int unposted, BigDecimal outputVat, BigDecimal inputVat, BigDecimal payable, Payment payment) {
    }

    record Overview(int year, LocalDate today, boolean vatRegistered, boolean annual, List<Term> terms, BigDecimal outputVat, BigDecimal inputVat,
                    BigDecimal payable) {
    }

    /** @param remarks merknad per MVA-kode, for linjene som krever det */
    record DeliverRequest(LocalDate deliveredOn, String reference, String fingerprint, Integer version,
                          Map<String, VatMessage.Remark> remarks) {
    }

    /** @param outstanding beløpet brukeren så. Er det et annet nå, avvises betalingen. */
    record PaidRequest(LocalDate paidOn, BigDecimal outstanding) {
    }

    record TermsRequest(Boolean annual, Integer fromYear) {
    }

    private record Company(boolean vatRegistered, LocalDate since) {
    }

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final FeatureService features;
    private final UnpostedDocuments unposted;
    private final AuditLog audit;
    private final Ledger ledger;
    private final Clock clock;

    VatReturns(CompanyContext context, JdbcClient jdbc, FeatureService features, UnpostedDocuments unposted, AuditLog audit, Ledger ledger, Clock clock) {
        this.context = context;
        this.jdbc = jdbc;
        this.features = features;
        this.unposted = unposted;
        this.audit = audit;
        this.ledger = ledger;
        this.clock = clock;
    }

    Overview overview(int year) {
        return inCompany(id -> {
            List<Term> terms = new ArrayList<>();
            boolean annual = annual(year);
            for (int term = annual ? WHOLE_YEAR : 1; term <= (annual ? WHOLE_YEAR : 6); term++) {
                Detail d = load(year, term);
                terms.add(new Term(term, d.from(), d.to(), d.deadline(), d.status(),
                    d.delivered().isEmpty() ? null : d.delivered().getLast().deliveredOn(), d.changed(), d.controls().unposted().size(),
                    d.amounts().outputVat(), d.amounts().inputVat(), d.amounts().payable(), d.payment()));
            }
            return new Overview(year, today(), company().vatRegistered(), annual, terms, sum(terms, Term::outputVat), sum(terms, Term::inputVat),
                sum(terms, Term::payable));
        });
    }

    Detail detail(int year, int term) {
        return inCompany(id -> load(year, term));
    }

    /** Velger årstermin eller tomånedlige terminer fra og med et år. År med leverte meldinger kan ikke endres. */
    void chooseTerms(TermsRequest request) {
        inCompany(id -> {
            int thisYear = today().getYear();
            if (request.annual() == null || request.fromYear() == null || request.fromYear() < thisYear - 1 || request.fromYear() > thisYear + 1) {
                throw ApiProblem.invalid("INVALID_TERMS", "Velg hvor ofte du leverer, og fra hvilket år.");
            }
            int year = request.fromYear();
            lockTerms(id);
            if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM vat_returns WHERE year >= ?)").param(year).query(Boolean.class).single()) {
                throw ApiProblem.conflict("TERMS_LOCKED", "Du har allerede levert MVA-melding for " + year + " eller senere. Velg et senere år.");
            }
            jdbc.sql("DELETE FROM vat_term_choices WHERE from_year >= ?").param(year).update();
            jdbc.sql("INSERT INTO vat_term_choices (company_id, from_year, annual) VALUES (current_company_id(), ?, ?)")
                .params(year, request.annual()).update();
            audit.record(AuditEvent.of("VAT_TERMS_CHANGED").actor(CurrentUsers.current().map(u -> u.id()).orElse(null)).company(id)
                .detail("fromYear", year).detail("annual", request.annual()));
            return null;
        });
    }

    /** Terminvalg og levering venter på hverandre, så et år aldri får begge deler */
    private void lockTerms(UUID company) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('vat-terms:' || ?, 0))").param(company.toString()).query(rs -> { });
    }

    private boolean annual(int year) {
        return jdbc.sql("SELECT annual FROM vat_term_choices WHERE from_year <= ? ORDER BY from_year DESC LIMIT 1").param(year)
            .query(Boolean.class).optional().orElse(false);
    }

    /** Låser meldingen slik den er nå. Er noe bokført siden brukeren så tallene, avvises leveringen. */
    Detail deliver(int year, int term, DeliverRequest request) {
        return inCompany(id -> {
            lockTerms(id);
            // Samme rad som bokføring låser, så ingen kan bokføre mens meldingen lagres
            jdbc.sql("""
                INSERT INTO journal_sequences (company_id, fiscal_year, next_number) VALUES (current_company_id(), ?, 1)
                ON CONFLICT (company_id, fiscal_year) DO NOTHING""").param(year).update();
            int lastEntry = jdbc.sql("SELECT next_number - 1 FROM journal_sequences WHERE company_id = current_company_id() AND fiscal_year = ? FOR UPDATE")
                .param(year).query(Integer.class).single();
            Detail d = load(year, term);
            if (!d.vatRegistered()) {
                throw ApiProblem.conflict("VAT_NOT_REGISTERED", "Foretaket er ikke registrert i MVA-registeret.");
            }
            if (!d.today().isAfter(d.to())) {
                throw ApiProblem.conflict("TERM_NOT_ENDED", "Terminen er ikke slutt ennå.");
            }
            int version = d.delivered().size() + 1;
            if (request.version() == null || request.version() != version) {
                throw ApiProblem.conflict("ALREADY_DELIVERED", "Meldingen er allerede markert som levert. Last siden på nytt.");
            }
            if (version > 1 && !d.changed()) {
                throw ApiProblem.conflict("NOT_CHANGED", "Tallene er de samme som i den leverte meldingen.");
            }
            if (!d.fingerprint().equals(request.fingerprint())) {
                throw ApiProblem.conflict("NUMBERS_CHANGED",
                    "Noe er bokført i terminen siden du åpnet siden. Se over tallene på nytt, og sjekk det du leverte.");
            }
            LocalDate earliest = version == 1 ? d.to().plusDays(1) : d.delivered().getLast().deliveredOn();
            LocalDate date = request.deliveredOn();
            if (date == null || date.isBefore(earliest) || date.isAfter(d.today())) {
                throw ApiProblem.invalid("INVALID_DATE", version == 1
                    ? "Levert dato må være etter at terminen var slutt, og ikke fram i tid."
                    : "Levert dato kan ikke være før den forrige meldingen eller fram i tid.");
            }
            String reference = request.reference() == null || request.reference().isBlank() ? null : request.reference().strip();
            if (reference != null && (reference.length() > 100 || reference.chars().anyMatch(Character::isISOControl))) {
                throw ApiProblem.invalid("INVALID_REFERENCE", "Referansen kan ha maks 100 tegn.");
            }
            Map<String, VatMessage.Remark> remarks = request.remarks() == null ? Map.of() : request.remarks();
            if (d.lines().stream().anyMatch(l -> l.remarkRequired() && remarks.get(l.code()) == null)) {
                throw ApiProblem.invalid("REMARK_REQUIRED", "Velg hvorfor beløpet er negativt. Skatteetaten krever det.");
            }
            UUID actor = CurrentUsers.current().map(u -> u.id()).orElse(null);
            UUID returnId = jdbc.sql("""
                INSERT INTO vat_returns (company_id, year, term, version, delivered_on, reference, last_entry_number, created_by)
                VALUES (current_company_id(), ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """).params(year, term, version, date, reference, lastEntry, actor).query(UUID.class).single();
            for (Line line : d.lines()) {
                jdbc.sql("INSERT INTO vat_return_lines (company_id, return_id, vat_code, base, vat, remark) VALUES (current_company_id(), ?, ?, ?, ?, ?)")
                    .params(returnId, line.code(), line.base(), line.vat(), line.remarkRequired() ? remarks.get(line.code()).name() : null).update();
            }
            settle(returnId, d);
            // Ingen beløp i revisjonssporet
            audit.record(AuditEvent.of("VAT_RETURN_DELIVERED").actor(actor).company(id)
                .detail("year", year).detail("term", term).detail("version", version));
            return load(year, term);
        });
    }

    /**
     * Flytter MVA-en i meldingen til 2740, datert siste dag i terminen. Står noe flyttet fra før, flyttes bare forskjellen.
     * Meldingen er i hele kroner, så ørene føres som øreavrunding.
     */
    private void settle(UUID returnId, Detail d) {
        List<JournalDraft.Line> lines = new ArrayList<>();
        BigDecimal[] rest = {BigDecimal.ZERO};
        jdbc.sql("""
            SELECT l.account_number, sum(l.credit - l.debit) AS balance
            FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
            WHERE e.entry_date BETWEEN ? AND ? AND (l.account_number LIKE '270%' OR l.account_number LIKE '271%')
              AND (l.vat_code IS NOT NULL OR e.source_type = 'VAT_SETTLEMENT')
            GROUP BY l.account_number HAVING sum(l.credit - l.debit) <> 0 ORDER BY l.account_number
            """).params(d.from(), d.to()).query(rs -> {
                BigDecimal balance = rs.getBigDecimal("balance");
                lines.add(signed(rs.getString("account_number"), balance.negate()));
                rest[0] = rest[0].add(balance);
            });
        BigDecimal move = d.amounts().payable().subtract(settled(d.from(), d.to()));
        if (move.signum() != 0) {
            lines.add(signed("2740", move));
        }
        BigDecimal rounding = rest[0].subtract(move);
        if (rounding.signum() != 0) {
            lines.add(signed("7740", rounding));
        }
        if (!lines.isEmpty()) {
            ledger.post(new JournalDraft(d.to(), "MVA-oppgjør " + name(d.year(), d.term()), "VAT_SETTLEMENT", returnId, lines));
        }
    }

    /** Positivt beløp er kredit, negativt er debet */
    private static JournalDraft.Line signed(String account, BigDecimal credit) {
        return credit.signum() > 0 ? JournalDraft.Line.credit(account, credit, "MVA-oppgjør")
            : JournalDraft.Line.debit(account, credit.negate(), "MVA-oppgjør");
    }

    private static String name(int year, int term) {
        return (term == WHOLE_YEAR ? "årstermin " : term + ". termin ") + year;
    }

    private BigDecimal settled(LocalDate from, LocalDate to) {
        return jdbc.sql("""
            SELECT coalesce(sum(l.credit - l.debit), 0) FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
            WHERE e.entry_date BETWEEN ? AND ? AND e.source_type = 'VAT_SETTLEMENT' AND l.account_number = '2740'
            """).params(from, to).query(BigDecimal.class).single();
    }

    private Payment payment(int year, int term, LocalDate from, LocalDate to) {
        BigDecimal paid = jdbc.sql("SELECT coalesce(sum(amount), 0) FROM vat_payments WHERE year = ? AND term = ?")
            .params(year, term).query(BigDecimal.class).single();
        LocalDate paidOn = jdbc.sql("""
            SELECT p.paid_on FROM vat_payments p WHERE p.year = ? AND p.term = ? AND p.reverses_id IS NULL
              AND NOT EXISTS (SELECT 1 FROM vat_payments r WHERE r.reverses_id = p.id) ORDER BY p.created_at DESC LIMIT 1
            """).params(year, term).query(LocalDate.class).optional().orElse(null);
        return new Payment(settled(from, to).subtract(paid), paid, paidOn);
    }

    /** Brukeren har betalt i nettbanken, eller fått pengene fra Skatteetaten. Hele det som står igjen føres. */
    Detail markPaid(int year, int term, PaidRequest request) {
        return inCompany(id -> {
            lockTerms(id);
            Detail d = load(year, term);
            BigDecimal amount = d.payment().outstanding();
            if (amount.signum() == 0) {
                throw ApiProblem.conflict("NOTHING_TO_PAY", "Det er ikke noe utestående for denne terminen.");
            }
            if (request.outstanding() == null || request.outstanding().compareTo(amount) != 0) {
                throw ApiProblem.conflict("AMOUNT_CHANGED", "Beløpet er endret siden du åpnet siden. Last siden på nytt.");
            }
            LocalDate date = request.paidOn();
            if (date == null || !date.isAfter(d.to()) || date.isAfter(d.today())) {
                throw ApiProblem.invalid("INVALID_PAID_ON", "Betalt dato må være etter at terminen var slutt, og ikke fram i tid.");
            }
            postPayment(id, d, date, amount, null);
            return load(year, term);
        });
    }

    /** Angrer siste betaling med en motpost på dagens dato. */
    Detail undoPaid(int year, int term) {
        return inCompany(id -> {
            lockTerms(id);
            Detail d = load(year, term);
            var last = jdbc.sql("""
                SELECT p.id, p.amount FROM vat_payments p WHERE p.year = ? AND p.term = ? AND p.reverses_id IS NULL
                  AND NOT EXISTS (SELECT 1 FROM vat_payments r WHERE r.reverses_id = p.id) ORDER BY p.created_at DESC LIMIT 1
                """).params(year, term).query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getBigDecimal("amount"))).optional()
                .orElseThrow(() -> ApiProblem.conflict("NOT_PAID", "Terminen er ikke markert som betalt."));
            postPayment(id, d, d.today(), last.getValue().negate(), last.getKey());
            return load(year, term);
        });
    }

    private void postPayment(UUID company, Detail d, LocalDate date, BigDecimal amount, UUID reverses) {
        UUID paymentId = UUID.randomUUID();
        UUID actor = CurrentUsers.current().map(u -> u.id()).orElse(null);
        String text = (reverses != null ? "Angret betaling av MVA " : amount.signum() > 0 ? "Betalt MVA " : "Mottatt MVA ") + name(d.year(), d.term());
        BigDecimal size = amount.abs();
        PostedEntry entry = ledger.post(new JournalDraft(date, text, "VAT_PAYMENT", paymentId, List.of(
            JournalDraft.Line.debit(amount.signum() > 0 ? "2740" : "1920", size, text),
            JournalDraft.Line.credit(amount.signum() > 0 ? "1920" : "2740", size, text))));
        jdbc.sql("""
            INSERT INTO vat_payments (id, company_id, year, term, paid_on, amount, reverses_id, journal_entry_id, created_by)
            VALUES (?, current_company_id(), ?, ?, ?, ?, ?, ?, ?)
            """).params(paymentId, d.year(), d.term(), date, amount, reverses, entry.id(), actor).update();
        audit.record(AuditEvent.of(reverses == null ? "VAT_MARKED_PAID" : "VAT_PAYMENT_REVERSED").actor(actor).company(company)
            .detail("year", d.year()).detail("term", d.term()).detail("journalEntry", entry.reference()));
    }

    private Detail load(int year, int term) {
        if (annual(year) != (term == WHOLE_YEAR)) {
            throw ApiProblem.invalid("INVALID_TERM", "Terminen finnes ikke for dette året.");
        }
        LocalDate from = LocalDate.of(year, term == WHOLE_YEAR ? 1 : term * 2 - 1, 1);
        LocalDate to = from.plusMonths(term == WHOLE_YEAR ? 12 : 2).minusDays(1);
        LocalDate deadline = VatDeadline.of(year, term);
        LocalDate today = today();
        Company company = company();
        List<Line> lines = lines(from, to, 0);
        Amounts amounts = amounts(lines.stream().map(l -> new DeliveredLine(l.code(), l.base(), l.vat())).toList());
        List<Delivered> delivered = delivered(year, term);
        boolean changed = !delivered.isEmpty() && !nonZero(delivered.getLast().lines())
            .equals(nonZero(lines.stream().map(l -> new DeliveredLine(l.code(), l.base(), l.vat())).toList()));
        List<Posting> late = changed ? lateEntries(year, term, from, to) : List.of();
        List<UnpostedDocuments.Item> missing = today.isBefore(from) ? List.of() : unposted.between(from, to);
        Controls controls = new Controls(missing, lines.stream().allMatch(VatReturns::rateMatches), ledgerMatches(from, to, lines));

        boolean empty = lines.stream().allMatch(l -> l.postings().isEmpty());
        Status status;
        if (!delivered.isEmpty()) {
            status = Status.DELIVERED;
        } else if (!today.isAfter(to)) {
            status = Status.NOT_STARTED;
        } else if (empty && to.isBefore(company.since())) {
            status = Status.OUTSIDE;
        } else if (today.isAfter(deadline)) {
            status = Status.OVERDUE;
        } else {
            status = missing.isEmpty() ? Status.READY : Status.IN_PROGRESS;
        }
        return new Detail(year, term, from, to, deadline, today, status, company.vatRegistered(), lines, amounts,
            fingerprint(year, term, lines), controls, delivered, changed, late, payment(year, term, from, to));
    }

    /** Linjene i meldingen. Salg er kredit, kjøp er debet; kreditnotaer og korrigeringer trekker fra. */
    private List<Line> lines(LocalDate from, LocalDate to, int afterEntry) {
        Map<String, List<Posting>> byCode = new LinkedHashMap<>();
        jdbc.sql("""
            SELECT l.vat_code, e.id, e.fiscal_year, e.entry_number, e.entry_date, e.description, e.source_type, e.source_id,
                   sum(CASE WHEN l.account_number LIKE '270%' OR l.account_number LIKE '271%' THEN 0 ELSE l.credit - l.debit END) AS base,
                   sum(CASE WHEN l.account_number LIKE '270%' OR (l.account_number LIKE '271%' AND l.vat_code <> '86')
                       THEN l.credit - l.debit ELSE 0 END) AS vat
            FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
            WHERE e.entry_date BETWEEN ? AND ? AND e.entry_number > ? AND l.vat_code IS NOT NULL
            GROUP BY l.vat_code, e.id
            ORDER BY e.entry_date, e.entry_number
            """).params(from, to, afterEntry).query(rs -> {
                Code code = code(rs.getString("vat_code"));
                BigDecimal base = rs.getBigDecimal("base");
                BigDecimal vat = rs.getBigDecimal("vat");
                byCode.computeIfAbsent(rs.getString("vat_code"), k -> new ArrayList<>()).add(new Posting(
                    rs.getObject("id", UUID.class), rs.getInt("fiscal_year") + "-" + rs.getInt("entry_number"),
                    rs.getObject("entry_date", LocalDate.class), rs.getString("description"), rs.getString("source_type"),
                    rs.getObject("source_id", UUID.class), code.sale ? base : base.negate(),
                    code.output() ? vat : vat.negate()));
            });
        List<Line> lines = new ArrayList<>();
        for (Code code : Code.values()) {
            List<Posting> postings = byCode.getOrDefault(code.code, List.of());
            if (code.always() || !postings.isEmpty()) {
                var amounts = new DeliveredLine(code.code, whole(sum(postings, Posting::base)), whole(sum(postings, Posting::vat)));
                boolean remark = VatMessage.needsRemark(amounts);
                boolean creditNote = postings.stream().anyMatch(p -> p.sourceType().equals("CREDIT_NOTE"));
                lines.add(new Line(code.code, code.sale, amounts.base(), amounts.vat(), postings, remark,
                    remark && creditNote ? VatMessage.Remark.CREDIT_NOTE : null));
            }
        }
        return List.copyOf(lines);
    }

    private List<Posting> lateEntries(int year, int term, LocalDate from, LocalDate to) {
        int last = jdbc.sql("SELECT last_entry_number FROM vat_returns WHERE year = ? AND term = ? ORDER BY version DESC LIMIT 1")
            .params(year, term).query(Integer.class).single();
        // Ett bilag kan ha flere koder. Da slås de sammen til én rad.
        Map<UUID, Posting> entries = new LinkedHashMap<>();
        lines(from, to, last).stream().flatMap(l -> l.postings().stream()).forEach(p -> entries.merge(p.entryId(), p,
            (a, b) -> new Posting(a.entryId(), a.reference(), a.date(), a.description(), a.sourceType(), a.sourceId(),
                a.base().add(b.base()), a.vat().add(b.vat()))));
        return List.copyOf(entries.values());
    }

    private List<Delivered> delivered(int year, int term) {
        Map<Integer, List<DeliveredLine>> lines = new LinkedHashMap<>();
        Map<Integer, Object[]> heads = new LinkedHashMap<>();
        jdbc.sql("""
            SELECT r.version, r.delivered_on, r.reference, l.vat_code, l.base, l.vat
            FROM vat_returns r JOIN vat_return_lines l ON l.return_id = r.id
            WHERE r.year = ? AND r.term = ? ORDER BY r.version
            """).params(year, term).query(rs -> {
                int version = rs.getInt("version");
                heads.put(version, new Object[] {rs.getObject("delivered_on", LocalDate.class), rs.getString("reference")});
                lines.computeIfAbsent(version, k -> new ArrayList<>())
                    .add(new DeliveredLine(rs.getString("vat_code"), rs.getBigDecimal("base"), rs.getBigDecimal("vat")));
            });
        return heads.entrySet().stream().map(e -> {
            List<DeliveredLine> l = List.copyOf(lines.get(e.getKey()));
            return new Delivered(e.getKey(), (LocalDate) e.getValue()[0], (String) e.getValue()[1], amounts(l), l);
        }).toList();
    }

    /** MVA på kontoene 270x og 271x skal være det samme som MVA på linjene med kode, på øret. */
    private boolean ledgerMatches(LocalDate from, LocalDate to, List<Line> lines) {
        BigDecimal accounts = jdbc.sql("""
            SELECT coalesce(sum(l.credit - l.debit), 0) FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
            WHERE e.entry_date BETWEEN ? AND ? AND (l.account_number LIKE '270%' OR l.account_number LIKE '271%')
              AND e.source_type <> 'VAT_SETTLEMENT'
            """).params(from, to).query(BigDecimal.class).single();
        // Kode 86 går i null. Er beregnet MVA og fradrag ulike, gir kontoene en forskjell her.
        BigDecimal coded = lines.stream().filter(l -> code(l.code()) != Code.FOREIGN).map(l -> l.sale() ? sum(l.postings(), Posting::vat) : sum(l.postings(), Posting::vat).negate())
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        return accounts.compareTo(coded) == 0;
    }

    private static boolean rateMatches(Line line) {
        return line.base().multiply(code(line.code()).rate).subtract(line.vat()).abs().compareTo(TOLERANCE) <= 0;
    }

    private static Amounts amounts(List<DeliveredLine> lines) {
        BigDecimal output = sum(lines.stream().filter(l -> code(l.code()).output()).toList(), DeliveredLine::vat);
        BigDecimal input = sum(lines.stream().filter(l -> !code(l.code()).sale).toList(), DeliveredLine::vat);
        return new Amounts(output, input, output.subtract(input));
    }

    private static Map<String, String> nonZero(List<DeliveredLine> lines) {
        Map<String, String> result = new LinkedHashMap<>();
        lines.stream().filter(l -> l.base().signum() != 0 || l.vat().signum() != 0)
            .forEach(l -> result.put(l.code(), l.base().toBigInteger() + "/" + l.vat().toBigInteger()));
        return result;
    }

    private static String fingerprint(int year, int term, List<Line> lines) {
        StringBuilder text = new StringBuilder(year + "-" + term);
        lines.forEach(l -> text.append('|').append(l.code()).append(':').append(l.base().toBigInteger()).append(':').append(l.vat().toBigInteger()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Company company() {
        return jdbc.sql("SELECT vat_registered, created_at FROM companies WHERE id = current_company_id()")
            .query((rs, n) -> new Company(rs.getBoolean(1), LocalDate.ofInstant(rs.getTimestamp(2).toInstant(), OSLO))).single();
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), OSLO);
    }

    private static Code code(String code) {
        for (Code c : Code.values()) {
            if (c.code.equals(code)) {
                return c;
            }
        }
        throw new IllegalStateException("Ukjent MVA-kode i hovedboken: " + code);
    }

    private static BigDecimal whole(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.DOWN);
    }

    private static <T> BigDecimal sum(List<T> list, Function<T, BigDecimal> value) {
        return list.stream().map(value).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private <T> T inCompany(Function<UUID, T> work) {
        return context.withApprovedCompany(id -> {
            if (!features.enabled(Reports.FEATURE) || !features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(id);
        });
    }
}
