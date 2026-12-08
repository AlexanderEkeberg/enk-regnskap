package no.aeregnskap.accounting;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.company.CompanyProfiles;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

/**
 * SAF-T Regnskap (Skatteetatens standardformat) for ett regnskapsår. Alle beløp leses rett fra hovedboken;
 * ingenting regnes ut på nytt. Skjemaene som filen kontrolleres mot, ligger i testene.
 */
@Service
class SaftExport {

    static final String FEATURE = "saft";
    static final String NAMESPACE = "urn:StandardAuditFile-Taxation-Financial:NO";
    private static final ZoneId OSLO = ZoneId.of("Europe/Oslo");
    private static final String RECEIVABLES = "1500";
    private static final String PAYABLES = "2400";
    private static final String RETAINED_EQUITY = "2050";

    /** Kontoene våre i næringsspesifikasjonen. Alle kontoer i kontoplanen må stå her (sjekkes i testene). */
    record Grouping(String category, String code) {
    }

    static final Map<String, Grouping> GROUPINGS = Map.ofEntries(
        Map.entry("1500", new Grouping("balanseverdiForOmloepsmiddel", "1500")),
        Map.entry("1920", new Grouping("balanseverdiForOmloepsmiddel", "1920")),
        Map.entry("2000", new Grouping("egenkapital", "2000")),
        Map.entry("2050", new Grouping("egenkapital", "2050")),
        Map.entry("2400", new Grouping("kortsiktigGjeld", "2400")),
        Map.entry("2700", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2701", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2702", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2704", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2710", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2711", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2712", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2714", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("2740", new Grouping("kortsiktigGjeld", "2740")),
        Map.entry("3000", new Grouping("salgsinntekt", "3000")),
        Map.entry("3100", new Grouping("salgsinntekt", "3100")),
        Map.entry("3200", new Grouping("salgsinntekt", "3200")),
        Map.entry("4300", new Grouping("varekostnad", "4005")),
        Map.entry("4500", new Grouping("varekostnad", "4500")),
        Map.entry("6100", new Grouping("annenDriftskostnad", "6100")),
        Map.entry("6300", new Grouping("annenDriftskostnad", "6300")),
        Map.entry("6340", new Grouping("annenDriftskostnad", "6340")),
        Map.entry("6360", new Grouping("annenDriftskostnad", "6395")),
        Map.entry("6400", new Grouping("annenDriftskostnad", "6400")),
        Map.entry("6510", new Grouping("annenDriftskostnad", "6500")),
        Map.entry("6540", new Grouping("annenDriftskostnad", "6500")),
        Map.entry("6551", new Grouping("annenDriftskostnad", "6500")),
        Map.entry("6553", new Grouping("annenDriftskostnad", "6350")),
        Map.entry("6554", new Grouping("annenDriftskostnad", "6350")),
        Map.entry("6620", new Grouping("annenDriftskostnad", "6695")),
        Map.entry("6705", new Grouping("annenDriftskostnad", "6700")),
        Map.entry("6725", new Grouping("annenDriftskostnad", "6700")),
        Map.entry("6790", new Grouping("annenDriftskostnad", "6700")),
        Map.entry("6800", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("6820", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("6840", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("6860", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("6900", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("6907", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("6940", new Grouping("annenDriftskostnad", "6995")),
        Map.entry("7000", new Grouping("annenDriftskostnad", "7000")),
        Map.entry("7020", new Grouping("annenDriftskostnad", "7020")),
        Map.entry("7040", new Grouping("annenDriftskostnad", "7040")),
        Map.entry("7100", new Grouping("annenDriftskostnad", "7155")),
        Map.entry("7140", new Grouping("annenDriftskostnad", "7165")),
        Map.entry("7320", new Grouping("annenDriftskostnad", "7330")),
        Map.entry("7350", new Grouping("annenDriftskostnad", "7350")),
        Map.entry("7360", new Grouping("annenDriftskostnad", "7370")),
        Map.entry("7400", new Grouping("annenDriftskostnad", "7400")),
        Map.entry("7420", new Grouping("annenDriftskostnad", "7420")),
        Map.entry("7500", new Grouping("annenDriftskostnad", "7500")),
        Map.entry("7740", new Grouping("annenDriftskostnad", "7700")),
        Map.entry("7770", new Grouping("annenDriftskostnad", "7700")),
        Map.entry("7790", new Grouping("annenDriftskostnad", "7700")),
        Map.entry("8040", new Grouping("finansinntekt", "8050")),
        Map.entry("8060", new Grouping("finansinntekt", "8060")),
        Map.entry("8140", new Grouping("finanskostnad", "8150")),
        Map.entry("8160", new Grouping("finanskostnad", "8160")));

    /** Standardkodene vi bokfører med. «Unntatt» (6) har ingen sats; «fritatt» (5) har satsen 0. */
    private record Tax(String description, String percent) {
    }

    private static final Map<String, Tax> TAXES = Map.of(
        "1", new Tax("Inngående merverdiavgift, høy sats", "25"),
        "11", new Tax("Inngående merverdiavgift, middels sats", "15"),
        "13", new Tax("Inngående merverdiavgift, lav sats", "12"),
        "3", new Tax("Utgående merverdiavgift, høy sats", "25"),
        "31", new Tax("Utgående merverdiavgift, middels sats", "15"),
        "33", new Tax("Utgående merverdiavgift, lav sats", "12"),
        "5", new Tax("Innenlands omsetning fritatt for merverdiavgift", "0"),
        "6", new Tax("Omsetning utenfor merverdiavgiftsloven", null),
        "86", new Tax("Tjenester kjøpt fra utlandet med fradragsrett, høy sats", "25"));

    record File(String name, byte[] content) {
    }

    private record Line(int number, String account, BigDecimal debit, BigDecimal credit, String vatCode, UUID customer,
                        UUID supplier, String text) {
    }

    private record Entry(String reference, LocalDate date, LocalDate registered, String text, List<Line> lines) {
    }

    private record Party(UUID id, String orgNumber, String name, String address, String postalCode, String city) {
    }

    /** Saldo = debet − kredit */
    private static final class Balance {
        private BigDecimal opening = BigDecimal.ZERO;
        private BigDecimal closing = BigDecimal.ZERO;

        private void add(BigDecimal amount, boolean before) {
            closing = closing.add(amount);
            if (before) {
                opening = opening.add(amount);
            }
        }
    }

    private final CompanyContext context;
    private final CompanyProfiles profiles;
    private final JdbcClient jdbc;
    private final FeatureService features;
    private final Clock clock;
    private final String version;

    SaftExport(CompanyContext context, CompanyProfiles profiles, JdbcClient jdbc, FeatureService features, Clock clock,
               @Value("${regnskap.version:utvikling}") String version) {
        this.context = context;
        this.profiles = profiles;
        this.jdbc = jdbc;
        this.features = features;
        this.clock = clock;
        this.version = version;
    }

    File export(int year) {
        return context.withApprovedCompany(id -> {
            if (!features.enabled(Reports.FEATURE) || !features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            List<Entry> entries = entries(year);
            if (entries.isEmpty()) {
                throw ApiProblem.invalid("NO_ENTRIES", "Ingenting er bokført i " + year + ", så det er ingenting å eksportere.");
            }
            LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), OSLO);
            var profile = profiles.current();
            try {
                var out = new ByteArrayOutputStream();
                XMLStreamWriter xml = XMLOutputFactory.newFactory().createXMLStreamWriter(out, StandardCharsets.UTF_8.name());
                xml.writeStartDocument("UTF-8", "1.0");
                xml.writeStartElement("AuditFile");
                xml.writeDefaultNamespace(NAMESPACE);
                header(xml, year, now.toLocalDate(), profile);
                masterFiles(xml, year, entries);
                ledger(xml, year, entries);
                xml.writeEndElement();
                xml.writeEndDocument();
                xml.close();
                return new File("SAF-T Financial_" + profile.orgNumber() + "_"
                    + now.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + ".xml", out.toByteArray());
            } catch (XMLStreamException e) {
                throw new IllegalStateException("Kunne ikke skrive SAF-T-filen", e);
            }
        });
    }

    private void header(XMLStreamWriter xml, int year, LocalDate today, CompanyProfiles.CompanyProfile profile) throws XMLStreamException {
        xml.writeStartElement("Header");
        // 1.40 er påkrevd for perioder fra 1.1.2027. Den har ingen nye felt som gjelder oss.
        text(xml, "AuditFileVersion", year >= 2027 ? "1.40" : "1.30", 9);
        text(xml, "AuditFileCountry", "NO", 2);
        text(xml, "AuditFileDateCreated", today.toString(), 10);
        text(xml, "SoftwareCompanyName", "AE Regnskap", 70);
        text(xml, "SoftwareID", "AE Regnskap", 256);
        text(xml, "SoftwareVersion", version, 18);
        xml.writeStartElement("Company");
        text(xml, "RegistrationNumber", profile.orgNumber(), 35);
        text(xml, "Name", profile.name(), 256);
        record Setup(String address, String postalCode, String city, String bank, String email, String phone) {
        }
        Setup setup = jdbc.sql("""
                SELECT address_line, postal_code, city, bank_account, email, phone
                FROM company_invoice_settings WHERE company_id = current_company_id()""")
            .query((rs, n) -> new Setup(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)))
            .optional().orElse(new Setup(null, null, null, null, null, null));
        address(xml, setup.address(), setup.postalCode(), setup.city());
        contact(xml, setup.phone(), setup.email());
        if (profile.vatRegistered()) {
            xml.writeStartElement("TaxRegistration");
            text(xml, "TaxRegistrationNumber", profile.orgNumber(), 35);
            text(xml, "TaxAuthority", "Skatteetaten", 35);
            xml.writeEndElement();
        }
        if (setup.bank() != null) {
            xml.writeStartElement("BankAccount");
            text(xml, "BankAccountNumber", setup.bank(), 35);
            xml.writeEndElement();
        }
        xml.writeEndElement();
        text(xml, "DefaultCurrencyCode", "NOK", 3);
        xml.writeStartElement("SelectionCriteria");
        text(xml, "PeriodStart", "1", 2);
        text(xml, "PeriodStartYear", String.valueOf(year), 4);
        text(xml, "PeriodEnd", "12", 2);
        text(xml, "PeriodEndYear", String.valueOf(year), 4);
        xml.writeEndElement();
        text(xml, "TaxAccountingBasis", "A", 18);
        xml.writeEndElement();
    }

    /** Kontaktpersonen er eieren. Skjemaet krever både fornavn og etternavn. */
    private static void contact(XMLStreamWriter xml, String phone, String email) throws XMLStreamException {
        String name = CurrentUsers.current().map(u -> u.fullName()).orElse("").strip();
        int space = name.lastIndexOf(' ');
        xml.writeStartElement("Contact");
        xml.writeStartElement("ContactPerson");
        text(xml, "FirstName", space < 0 ? "NotUsed" : name.substring(0, space), 35);
        text(xml, "LastName", name.isEmpty() ? "NotUsed" : name.substring(space + 1), 70);
        xml.writeEndElement();
        // En avkortet adresse eller et avkortet nummer er feil, så for lange verdier utelates
        if (phone != null && phone.strip().length() <= 18) {
            text(xml, "Telephone", phone, 18);
        }
        if (email != null && email.strip().length() <= 70) {
            text(xml, "Email", email, 70);
        }
        xml.writeEndElement();
    }

    private void masterFiles(XMLStreamWriter xml, int year, List<Entry> entries) throws XMLStreamException {
        xml.writeStartElement("MasterFiles");
        accounts(xml, year);
        parties(xml, year, entries, "Customers", "Customer", "customers", RECEIVABLES);
        parties(xml, year, entries, "Suppliers", "Supplier", "suppliers", PAYABLES);
        taxes(xml, entries);
        xml.writeEndElement();
    }

    private void accounts(XMLStreamWriter xml, int year) throws XMLStreamException {
        record Sum(String account, String type, boolean before, BigDecimal amount) {
        }
        var names = new LinkedHashMap<String, String>();
        jdbc.sql("SELECT number, name FROM accounts ORDER BY number").query(rs -> {
            names.put(rs.getString(1), rs.getString(2));
        });
        Map<String, Balance> balances = new TreeMap<>();
        for (Sum s : jdbc.sql("""
                SELECT l.account_number, a.type, e.fiscal_year < ? AS before, sum(l.debit - l.credit) AS amount
                FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id JOIN accounts a ON a.number = l.account_number
                WHERE e.fiscal_year <= ? GROUP BY 1, 2, 3""").params(year, year)
            .query((rs, n) -> new Sum(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBigDecimal(4))).list()) {
            // Resultatet fra tidligere år er egenkapital ved inngangen til året. Inntekter og kostnader starter på null.
            boolean earlierResult = s.before() && (s.type().equals("INCOME") || s.type().equals("EXPENSE"));
            balances.computeIfAbsent(earlierResult ? RETAINED_EQUITY : s.account(), k -> new Balance()).add(s.amount(), s.before());
        }
        xml.writeStartElement("GeneralLedgerAccounts");
        for (var e : balances.entrySet()) {
            Grouping grouping = GROUPINGS.get(e.getKey());
            if (grouping == null) {
                throw new IllegalStateException("Konto " + e.getKey() + " mangler kode for SAF-T");
            }
            xml.writeStartElement("Account");
            text(xml, "AccountID", e.getKey(), 70);
            text(xml, "AccountDescription", names.get(e.getKey()), 256);
            text(xml, "GroupingCategory", grouping.category(), 256);
            text(xml, "GroupingCode", grouping.code(), 35);
            text(xml, "AccountType", "GL", 2);
            balance(xml, e.getValue());
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    /** Kunder eller leverandører med bevegelse i året eller saldo ved inngangen til det. */
    private void parties(XMLStreamWriter xml, int year, List<Entry> entries, String list, String element, String table, String account)
            throws XMLStreamException {
        boolean customers = account.equals(RECEIVABLES);
        Map<UUID, Balance> balances = new LinkedHashMap<>();
        String party = customers ? "l.customer_id" : "v.supplier_id";
        jdbc.sql("SELECT " + party + " AS party, sum(l.debit - l.credit) AS amount FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id "
                + (customers ? "" : SUPPLIER_JOIN)
                + " WHERE l.account_number = ? AND e.fiscal_year < ? AND " + party + " IS NOT NULL GROUP BY 1 HAVING sum(l.debit - l.credit) <> 0")
            .params(account, year).query(rs -> {
                balances.computeIfAbsent(rs.getObject("party", UUID.class), k -> new Balance()).add(rs.getBigDecimal("amount"), true);
            });
        for (Entry e : entries) {
            for (Line l : e.lines()) {
                UUID id = customers ? l.customer() : l.supplier();
                if (id != null && l.account().equals(account)) {
                    balances.computeIfAbsent(id, k -> new Balance()).add(l.debit().subtract(l.credit()), false);
                }
            }
        }
        if (balances.isEmpty()) {
            return;
        }
        xml.writeStartElement(list);
        for (Party p : jdbc.sql("SELECT id, org_number, name, address_line, postal_code, city FROM " + table + " WHERE id = ANY(?) ORDER BY name, id")
            .param(balances.keySet().toArray(UUID[]::new))
            .query((rs, n) -> new Party(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)))
            .list()) {
            xml.writeStartElement(element);
            text(xml, "RegistrationNumber", p.orgNumber(), 35);
            text(xml, "Name", p.name(), 256);
            address(xml, p.address(), p.postalCode(), p.city());
            text(xml, element + "ID", id(p.id()), 35);
            xml.writeStartElement("BalanceAccount");
            text(xml, "AccountID", account, 70);
            balance(xml, balances.get(p.id()));
            xml.writeEndElement();
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private static void taxes(XMLStreamWriter xml, List<Entry> entries) throws XMLStreamException {
        var used = new java.util.TreeSet<String>();
        entries.forEach(e -> e.lines().stream().map(Line::vatCode).filter(java.util.Objects::nonNull).forEach(used::add));
        if (used.isEmpty()) {
            return;
        }
        xml.writeStartElement("TaxTable");
        xml.writeStartElement("TaxTableEntry");
        text(xml, "TaxType", "MVA", 9);
        text(xml, "Description", "Merverdiavgift", 256);
        for (String code : used) {
            Tax tax = TAXES.get(code);
            xml.writeStartElement("TaxCodeDetails");
            text(xml, "TaxCode", code, 70);
            text(xml, "Description", tax.description(), 256);
            text(xml, "TaxPercentage", tax.percent(), 9);
            text(xml, "Country", "NO", 2);
            text(xml, "StandardTaxCode", code, 9);
            text(xml, "BaseRate", "100", 3);
            xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.writeEndElement();
    }

    private static void ledger(XMLStreamWriter xml, int year, List<Entry> entries) throws XMLStreamException {
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (Entry e : entries) {
            for (Line l : e.lines()) {
                debit = debit.add(l.debit());
                credit = credit.add(l.credit());
            }
        }
        xml.writeStartElement("GeneralLedgerEntries");
        text(xml, "NumberOfEntries", String.valueOf(entries.size()), 18);
        amount(xml, "TotalDebit", debit);
        amount(xml, "TotalCredit", credit);
        xml.writeStartElement("Journal");
        text(xml, "JournalID", "HOVEDBOK", 18);
        text(xml, "Description", "Hovedbok", 256);
        text(xml, "Type", "GL", 9);
        for (Entry e : entries) {
            xml.writeStartElement("Transaction");
            text(xml, "TransactionID", e.reference(), 70);
            text(xml, "Period", String.valueOf(e.date().getMonthValue()), 2);
            text(xml, "PeriodYear", String.valueOf(year), 4);
            text(xml, "TransactionDate", e.date().toString(), 10);
            text(xml, "Description", e.text(), 256);
            text(xml, "SystemEntryDate", e.registered().toString(), 10);
            text(xml, "GLPostingDate", e.date().toString(), 10);
            for (int i = 0; i < e.lines().size(); i++) {
                line(xml, e, i);
            }
            xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.writeEndElement();
    }

    private static void line(XMLStreamWriter xml, Entry entry, int index) throws XMLStreamException {
        Line l = entry.lines().get(index);
        xml.writeStartElement("Line");
        text(xml, "RecordID", String.valueOf(l.number()), 18);
        text(xml, "AccountID", l.account(), 70);
        if (l.account().equals(RECEIVABLES) && l.customer() != null) {
            text(xml, "CustomerID", id(l.customer()), 35);
        }
        if (l.account().equals(PAYABLES) && l.supplier() != null) {
            text(xml, "SupplierID", id(l.supplier()), 35);
        }
        text(xml, "Description", l.text() == null || l.text().isBlank() ? entry.text() : l.text(), 256);
        boolean debit = l.debit().signum() > 0;
        BigDecimal base = debit ? l.debit() : l.credit();
        wrapped(xml, debit ? "DebitAmount" : "CreditAmount", base);
        if (l.vatCode() != null && !vatAccount(l)) {
            // MVA-en bokføres alltid på linjen rett etter grunnlaget, med samme kode og på samme side
            BigDecimal vat = BigDecimal.ZERO;
            if (index + 1 < entry.lines().size()) {
                Line next = entry.lines().get(index + 1);
                if (vatAccount(next) && l.vatCode().equals(next.vatCode())) {
                    vat = debit ? next.debit() : next.credit();
                }
            }
            xml.writeStartElement("TaxInformation");
            text(xml, "TaxType", "MVA", 9);
            text(xml, "TaxCode", l.vatCode(), 70);
            text(xml, "TaxPercentage", TAXES.get(l.vatCode()).percent(), 9);
            text(xml, "Country", "NO", 2);
            amount(xml, "TaxBase", base);
            wrapped(xml, debit ? "DebitTaxAmount" : "CreditTaxAmount", vat);
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private static boolean vatAccount(Line l) {
        return l.account().startsWith("27");
    }

    /** Leverandøren står på bilaget, ikke på linjen i hovedboken */
    private static final String SUPPLIER_JOIN = " LEFT JOIN vouchers v ON v.id = e.source_id AND e.source_type LIKE 'VOUCHER%' ";

    private List<Entry> entries(int year) {
        Map<UUID, Entry> entries = new LinkedHashMap<>();
        jdbc.sql("""
            SELECT e.id, e.entry_number, e.entry_date, e.created_at, e.description AS entry_text, l.line_number, l.account_number,
                   l.debit, l.credit, l.vat_code, l.customer_id, v.supplier_id, l.description
            FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id""" + SUPPLIER_JOIN + """
            WHERE e.fiscal_year = ? ORDER BY e.entry_number, l.line_number""").param(year).query(rs -> {
                UUID id = rs.getObject("id", UUID.class);
                Entry entry = entries.get(id);
                if (entry == null) {
                    entry = new Entry(year + "-" + rs.getInt("entry_number"), rs.getObject("entry_date", LocalDate.class),
                        rs.getTimestamp("created_at").toInstant().atZone(OSLO).toLocalDate(), rs.getString("entry_text"), new ArrayList<>());
                    entries.put(id, entry);
                }
                entry.lines().add(new Line(rs.getInt("line_number"), rs.getString("account_number"), rs.getBigDecimal("debit"),
                    rs.getBigDecimal("credit"), rs.getString("vat_code"), rs.getObject("customer_id", UUID.class),
                    rs.getObject("supplier_id", UUID.class), rs.getString("description")));
            });
        return List.copyOf(entries.values());
    }

    private static void address(XMLStreamWriter xml, String street, String postalCode, String city) throws XMLStreamException {
        if (street == null && postalCode == null && city == null) {
            return;
        }
        xml.writeStartElement("Address");
        text(xml, "StreetName", street, 256);
        text(xml, "City", city, 256);
        text(xml, "PostalCode", postalCode, 70);
        xml.writeEndElement();
    }

    private static void balance(XMLStreamWriter xml, Balance b) throws XMLStreamException {
        amount(xml, b.opening.signum() < 0 ? "OpeningCreditBalance" : "OpeningDebitBalance", b.opening.abs());
        amount(xml, b.closing.signum() < 0 ? "ClosingCreditBalance" : "ClosingDebitBalance", b.closing.abs());
    }

    private static void wrapped(XMLStreamWriter xml, String element, BigDecimal value) throws XMLStreamException {
        xml.writeStartElement(element);
        amount(xml, "Amount", value);
        xml.writeEndElement();
    }

    private static void amount(XMLStreamWriter xml, String element, BigDecimal value) throws XMLStreamException {
        text(xml, element, value.setScale(2).toPlainString(), 20);
    }

    /** Skriver ikke tomme felt. Fjerner tegn som ikke er lov i XML, og kutter til lengden skjemaet tillater. */
    private static void text(XMLStreamWriter xml, String element, String value, int max) throws XMLStreamException {
        if (value == null) {
            return;
        }
        String clean = value.replaceAll("[^\\x{20}-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}]", " ").strip();
        if (clean.isEmpty()) {
            return;
        }
        if (clean.codePointCount(0, clean.length()) > max) {
            clean = clean.substring(0, clean.offsetByCodePoints(0, max)).strip();
        }
        xml.writeStartElement(element);
        xml.writeCharacters(clean);
        xml.writeEndElement();
    }

    /** UUID uten bindestreker (32 tegn), siden skjemaet tillater høyst 35 */
    private static String id(UUID id) {
        return id.toString().replace("-", "");
    }
}
