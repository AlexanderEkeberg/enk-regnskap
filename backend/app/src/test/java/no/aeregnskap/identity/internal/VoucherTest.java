package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class VoucherTest extends BusinessTestSupport {

    private static final String ROOT = "/api/v1/vouchers";
    static final String DATE = LocalDate.now(ZoneId.of("Europe/Oslo")).toString();
    private static final byte[] XML = "<?xml version=\"1.0\"?><Invoice/>".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    static String addSupplier(ApiClient api) {
        var supplier = api.post("/api/v1/suppliers", Map.of("name", "Kontorbutikken"));
        assertThat(supplier.status()).isEqualTo(201);
        return supplier.json().get("id").asString();
    }

    static String upload(ApiClient api) {
        var upload = api.upload(ROOT, "regning.xml", "application/xml", XML);
        assertThat(upload.status()).isEqualTo(201);
        assertThat(upload.json().get("voucher").get("status").asString()).isEqualTo("DRAFT");
        return ROOT + "/" + upload.json().get("voucher").get("id").asString();
    }

    static Map<String, Object> purchase(String supplier, boolean paid, int version) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("supplierId", supplier);
        request.put("invoiceDate", DATE);
        request.put("invoiceNumber", "F-123");
        request.put("grossTotal", "240.00");
        request.put("paidAtPurchase", paid);
        request.put("version", version);
        request.put("lines", List.of(
            Map.of("account", "6800", "gross", "125.00", "vatRate", 25, "vatAmount", "25.00"),
            Map.of("account", "4300", "gross", "115.00", "vatRate", 15, "vatAmount", "15.00")));
        return request;
    }

    @Test
    void annetKontonummerEnnDetLagredeMaaBekreftesFoerBetaling() throws Exception {
        var api = approvedOwner().api();
        var supplier = api.post("/api/v1/suppliers", Map.of("name", "Trykkeriet", "bankAccount", "12345678903")).json().get("id").asString();
        var request = purchase(supplier, false, 0);
        request.put("bankAccount", "86011117947");
        var url = upload(api);
        assertThat(api.post(url + "/post", request).status()).isEqualTo(200);
        assertThat(api.post(url + "/pay", Map.of("date", DATE)).code()).isEqualTo("ACCOUNT_NOT_CHECKED");
        assertThat(api.get(url).json().get("voucher").get("status").asString()).isEqualTo("POSTED");
        var paid = api.post(url + "/pay", Map.of("date", DATE, "accountChecked", true));
        assertThat(paid.json().get("voucher").get("status").asString()).isEqualTo("PAID");

        // Betalt ved kjøp gir samme krav. Samme kontonummer som lagret trenger ingen bekreftelse.
        var atPurchase = purchase(supplier, true, 0);
        atPurchase.put("invoiceNumber", "F-124");
        atPurchase.put("bankAccount", "86011117947");
        var file = api.upload(ROOT, "regning2.xml", "application/xml", "<?xml version=\"1.0\"?><Invoice>2</Invoice>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var second = ROOT + "/" + file.json().get("voucher").get("id").asString();
        assertThat(api.post(second + "/post", atPurchase).code()).isEqualTo("ACCOUNT_NOT_CHECKED");
        assertThat(api.get(second).json().get("voucher").get("status").asString()).isEqualTo("DRAFT");
        atPurchase.put("bankAccount", "12345678903");
        assertThat(api.post(second + "/post", atPurchase).status()).isEqualTo(200);
    }

    @Test
    void utkastBokfoeresBetalesOgMotposteresUtenAaEndreOriginalen() throws Exception {
        var api = approvedOwner().api();
        var other = approvedOwner().api();
        var supplier = addSupplier(api);
        var url = upload(api);
        assertThat(api.bytes(url + "/file")).isEqualTo(XML);
        assertThat(other.get(url).status()).isEqualTo(404);
        assertThat(other.get(url + "/file").status()).isEqualTo(404);
        assertThat(api.put(url, purchase(supplier, false, 0)).status()).isEqualTo(200);
        assertThat(api.get(url).json().get("lines").size()).isEqualTo(2);
        assertThat(api.put(url, purchase(supplier, false, 0)).code()).isEqualTo("STALE_VERSION");

        var mismatch = purchase(supplier, false, 1);
        mismatch.put("grossTotal", "239.99");
        assertThat(api.post(url + "/post", mismatch).code()).isEqualTo("TOTAL_MISMATCH");
        var booked = api.post(url + "/post", purchase(supplier, false, 1));
        assertThat(booked.status()).as(String.valueOf(booked.json())).isEqualTo(200);
        assertThat(booked.json().get("voucher").get("status").asString()).isEqualTo("POSTED");
        assertThat(api.post(url + "/post", purchase(supplier, false, 1)).status()).isEqualTo(200);
        assertThat(api.put(url, purchase(supplier, false, 2)).code()).isEqualTo("VOUCHER_POSTED");
        assertThat(api.post(upload(api) + "/post", purchase(supplier, false, 0)).code()).isEqualTo("DUPLICATE_VOUCHER");

        String report = "/api/v1/accounting/trial-balance?year=" + DATE.substring(0, 4);
        var trial = api.get(report).json();
        assertThat(trial.get("totalDebit").decimalValue()).isEqualByComparingTo("240.00");
        assertThat(trial.get("totalCredit").decimalValue()).isEqualByComparingTo("240.00");
        assertThat(account(trial, "2400")).isEqualByComparingTo("-240.00");
        assertThat(account(trial, "2710")).isEqualByComparingTo("25.00");
        assertThat(account(trial, "2711")).isEqualByComparingTo("15.00");

        var pay = api.post(url + "/pay", Map.of("date", DATE));
        assertThat(pay.json().get("voucher").get("status").asString()).isEqualTo("PAID");
        assertThat(api.post(url + "/pay", Map.of("date", DATE)).status()).isEqualTo(200);
        assertThat(account(api.get(report).json(), "1920")).isEqualByComparingTo("-240.00");
        assertThat(account(api.get(report).json(), "2400")).isEqualByComparingTo("0.00");

        var correction = api.post(url + "/reverse", Map.of("date", DATE, "reason", "Feil kostnadskonto"));
        assertThat(correction.json().get("voucher").get("status").asString()).isEqualTo("REVERSED");
        var corrected = api.get(report).json();
        for (var row : corrected.get("accounts")) {
            assertThat(row.get("balance").decimalValue()).isEqualByComparingTo("0.00");
        }
        assertThat(api.bytes(url + "/file")).isEqualTo(XML);
        try (var connection = ownerConnection(); var statement = connection.prepareStatement(
            "UPDATE vouchers SET invoice_number = 'endret' WHERE id = ?")) {
            statement.setObject(1, java.util.UUID.fromString(booked.json().get("voucher").get("id").asString()));
            assertThatThrownBy(statement::executeUpdate).isInstanceOf(SQLException.class);
        }
    }

    @Test
    void fradragAvvisesForUregistrertForetakOgBetaltKjopBokfoeresMotBank() throws Exception {
        var api = approvedOwnerWithoutInvoiceSetup().api();
        var supplier = addSupplier(api);
        var url = upload(api);
        assertThat(api.post(url + "/post", purchase(supplier, true, 0)).code()).isEqualTo("VAT_NOT_REGISTERED");
        var request = purchase(supplier, true, 0);
        request.put("lines", List.of(Map.of("account", "6800", "gross", "240.00", "vatRate", 0, "vatAmount", "0")));
        var result = api.post(url + "/post", request);
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.json().get("voucher").get("status").asString()).isEqualTo("PAID");
        var trial = api.get("/api/v1/accounting/trial-balance?year=" + DATE.substring(0, 4)).json();
        assertThat(account(trial, "6800")).isEqualByComparingTo("240.00");
        assertThat(account(trial, "1920")).isEqualByComparingTo("-240.00");
    }

    static Map<String, Object> foreignPurchase(String supplier, String gross, String date) {
        var request = purchase(supplier, false, 0);
        request.put("invoiceDate", date);
        request.put("grossTotal", gross);
        request.put("lines", List.of(Map.of("account", "7320", "gross", gross, "vatRate", 0, "vatAmount", "0", "foreignService", true)));
        return request;
    }

    @Test
    void tjenesteFraUtlandetBeregnerMvaOgTrekkerDenFra() throws Exception {
        var api = approvedOwner().api();
        var supplier = addSupplier(api);
        var url = upload(api);
        var withVat = foreignPurchase(supplier, "1000.50", DATE);
        withVat.put("lines", List.of(Map.of("account", "7320", "gross", "1000.50", "vatRate", 25, "vatAmount", "200.10", "foreignService", true)));
        assertThat(api.post(url + "/post", withVat).code()).isEqualTo("FOREIGN_WITH_VAT");
        var booked = api.post(url + "/post", foreignPurchase(supplier, "1000.50", DATE));
        assertThat(booked.status()).as(String.valueOf(booked.json())).isEqualTo(200);
        assertThat(booked.json().get("lines").get(0).get("foreignService").asBoolean()).isTrue();

        String year = "?year=" + DATE.substring(0, 4);
        var trial = api.get("/api/v1/accounting/trial-balance" + year).json();
        assertThat(account(trial, "7320")).isEqualByComparingTo("1000.50");
        assertThat(account(trial, "2400")).isEqualByComparingTo("-1000.50");
        assertThat(account(trial, "2714")).as("halve øre rundes opp").isEqualByComparingTo("250.13");
        assertThat(account(trial, "2704")).isEqualByComparingTo("-250.13");
        assertThat(api.get("/api/v1/accounting/summary" + year).json().get("outputVat").decimalValue())
            .as("MVA på kjøp er ikke MVA på salg").isEqualByComparingTo("0");

        assertThat(api.post(url + "/reverse", Map.of("date", DATE, "reason", "Feil")).status()).isEqualTo(200);
        for (var row : api.get("/api/v1/accounting/trial-balance" + year).json().get("accounts")) {
            assertThat(row.get("balance").decimalValue()).isEqualByComparingTo("0.00");
        }

        setFlag("utlandskjop", "OFF");
        try {
            assertThat(api.put(upload(api), foreignPurchase(supplier, "100.00", DATE)).status()).isBetween(400, 499);
        } finally {
            setFlag("utlandskjop", "ALL");
        }

        var unregistered = approvedOwnerWithoutInvoiceSetup().api();
        assertThat(unregistered.post(upload(unregistered) + "/post", foreignPurchase(addSupplier(unregistered), "100.00", DATE)).code())
            .isEqualTo("VAT_NOT_REGISTERED");
    }

    @Test
    void tidligereKontoerForLeverandoerenForeslaasBareForEgetForetak() throws Exception {
        var api = approvedOwner().api();
        var other = approvedOwner().api();
        var supplier = addSupplier(api);
        var used = ROOT + "/used-accounts?supplierId=" + supplier;
        var url = upload(api);
        var request = foreignPurchase(supplier, "100.00", DATE);
        request.put("lines", List.of(Map.of("account", "6554", "gross", "100.00", "vatRate", 0, "vatAmount", "0", "foreignService", true)));
        assertThat(api.put(url, request).status()).isEqualTo(200);
        assertThat(api.get(used).json().size()).as("utkast teller ikke").isZero();

        request.put("version", 1);
        assertThat(api.post(url + "/post", request).status()).isEqualTo(200);
        var rows = api.get(used).json();
        assertThat(rows.size()).isEqualTo(1);
        assertThat(rows.get(0).get("account").asString()).isEqualTo("6554");
        assertThat(rows.get(0).get("foreignService").asBoolean()).isTrue();
        assertThat(other.get(used).json().size()).as("et annet foretak ser ingenting").isZero();

        assertThat(api.post(url + "/reverse", Map.of("date", DATE, "reason", "Feil konto")).status()).isEqualTo(200);
        assertThat(api.get(used).json().size()).as("korrigerte bilag teller ikke").isZero();
    }

    private static java.math.BigDecimal account(tools.jackson.databind.JsonNode trial, String number) {
        for (var row : trial.get("accounts")) {
            if (row.get("account").asString().equals(number)) {
                return row.get("balance").decimalValue();
            }
        }
        return java.math.BigDecimal.ZERO;
    }

    @Test
    void pdfOriginalenVisesSomBilderBareForEgetForetak() throws Exception {
        var api = approvedOwner().api();
        var other = approvedOwner().api();
        byte[] pdf;
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument(); var out = new java.io.ByteArrayOutputStream()) {
            for (int i = 0; i < 2; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                doc.addPage(page);
                try (var cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText("Faktura side " + (i + 1));
                    cs.endText();
                }
            }
            doc.save(out);
            pdf = out.toByteArray();
        }
        var upload = api.upload(ROOT, "regning.pdf", "application/pdf", pdf);
        assertThat(upload.status()).isEqualTo(201);
        var url = ROOT + "/" + upload.json().get("voucher").get("id").asString();

        assertThat(api.get(url + "/preview").json().get("pages").asInt()).isEqualTo(2);
        assertThat(other.get(url + "/preview").status()).isEqualTo(404);
        assertThat(other.get(url + "/preview/1").status()).isEqualTo(404);
        assertThat(api.get(url + "/preview/3").status()).isEqualTo(404);
        // XML-bilag har ingen sider å vise
        assertThat(api.get(upload(api) + "/preview").json().get("pages").asInt()).isZero();

        // Selve bildet krever pdftoppm (finnes i Docker-imaget, ikke nødvendigvis lokalt)
        boolean poppler = java.util.stream.Stream.of(System.getenv("PATH").split(java.io.File.pathSeparator))
            .anyMatch(dir -> java.nio.file.Files.isExecutable(java.nio.file.Path.of(dir, "pdftoppm")));
        if (poppler) {
            byte[] png = api.bytes(url + "/preview/1");
            assertThat(java.util.Arrays.copyOf(png, 4)).isEqualTo(new byte[] {(byte) 0x89, 'P', 'N', 'G'});
        }
    }

    @Test
    void utkastKanAvvisesOgHentesTilbakeMenBokfoerteBilagAldri() throws Exception {
        var api = approvedOwner().api();
        var other = approvedOwner().api();
        var supplier = addSupplier(api);
        var draft = upload(api);
        var draftId = draft.substring(ROOT.length() + 1);
        // Samme fil to ganger: den andre er et mulig duplikat
        var copy = api.upload(ROOT, "regning-kopi.xml", "application/xml", XML).json().get("voucher").get("id").asString();
        var rows = api.get(ROOT).json();
        boolean copyFlagged = false;
        boolean firstFlagged = true;
        for (var row : rows) {
            if (row.get("id").asString().equals(copy)) copyFlagged = row.get("duplicate").asBoolean();
            if (row.get("id").asString().equals(draftId)) firstFlagged = row.get("duplicate").asBoolean();
        }
        assertThat(copyFlagged).isTrue();
        assertThat(firstFlagged).isFalse();

        // Et annet foretak kan ikke avvise
        assertThat(other.post(ROOT + "/reject", Map.of("ids", List.of(copy), "reason", "DUPLICATE")).status()).isEqualTo(404);

        var rejected = api.post(ROOT + "/reject", Map.of("ids", List.of(copy), "reason", "DUPLICATE"));
        assertThat(rejected.status()).isEqualTo(200);
        assertThat(rejected.json().get(0).get("status").asString()).isEqualTo("REJECTED");
        assertThat(rejected.json().get(0).get("rejectReason").asString()).isEqualTo("DUPLICATE");
        // Avviste bilag kan ikke bokføres, og filen finnes fortsatt
        assertThat(api.post(ROOT + "/" + copy + "/post", purchase(supplier, false, 0)).code()).isEqualTo("VOUCHER_REJECTED");
        assertThat(api.bytes(ROOT + "/" + copy + "/file")).isEqualTo(XML);

        var restored = api.post(ROOT + "/restore", Map.of("ids", List.of(copy)));
        assertThat(restored.json().get(0).get("status").asString()).isEqualTo("DRAFT");

        // Bokførte bilag kan aldri avvises
        assertThat(api.post(draft + "/post", purchase(supplier, false, 0)).status()).isEqualTo(200);
        assertThat(api.post(ROOT + "/reject", Map.of("ids", List.of(draftId))).code()).isEqualTo("VOUCHER_POSTED");
        assertThat(api.post(ROOT + "/reject", Map.of("ids", List.of())).code()).isEqualTo("INVALID_SELECTION");
        assertThat(api.post(ROOT + "/reject", Map.of("ids", List.of(copy), "reason", "TULL")).code()).isEqualTo("INVALID_REASON");
    }

    @Test
    void vedleggSomIkkeErFakturaerMerkes() throws Exception {
        var api = approvedOwner().api();
        var spec = api.upload(ROOT, "Produktdatablad.pdf", "application/pdf", pdfWithText("Kettlebell 16 kg, stål"));
        assertThat(spec.json().get("voucher").get("notInvoice").asBoolean()).isTrue();
        var invoice = api.upload(ROOT, "dokument.pdf", "application/pdf", pdfWithText("Faktura 123 Å betale 100,00"));
        assertThat(invoice.json().get("voucher").get("notInvoice").asBoolean()).isFalse();
        var unknown = api.upload(ROOT, "dokument2.pdf", "application/pdf", pdfWithText("Vilkår for bruk av tjenesten"));
        assertThat(unknown.json().get("voucher").get("notInvoice").asBoolean()).isTrue();
    }

    @Test
    void fakturaIDollarBokfoeresIKronerOgKursforskjellenVedBetaling() throws Exception {
        var owner = approvedOwner();
        var api = owner.api();
        var supplier = addSupplier(api);
        try (var c = ownerConnection(); var st = c.createStatement()) {
            st.execute("INSERT INTO exchange_rates VALUES ('USD', '2026-01-05', 10.00), ('USD', '2026-01-06', 10.50) ON CONFLICT DO NOTHING");
        }
        var rate = api.get(ROOT + "/exchange-rate?currency=USD&date=2026-01-05").json();
        assertThat(rate.get("rate").decimalValue()).isEqualByComparingTo("10");
        assertThat(rate.get("date").asString()).isEqualTo("2026-01-05");
        assertThat(api.get(ROOT + "/exchange-rate?currency=XXX&date=2026-01-05").code()).isEqualTo("INVALID_CURRENCY");

        for (String[] t : new String[][] {{"1030.00", "8160", "30.00"}, {"980.00", "8060", "-20.00"}, {"1000.00", null, null}}) {
            var url = ROOT + "/" + api.upload(ROOT, "a.pdf", "application/pdf", pdfWithText("Faktura " + t[0])).json().get("voucher").get("id").asString();
            var request = purchase(supplier, false, 0);
            request.put("invoiceNumber", "USD-" + t[0]);
            request.put("invoiceDate", "2026-01-05");
            request.put("dueDate", null);
            request.put("grossTotal", "1000.00");
            request.put("currency", "USD");
            request.put("foreignTotal", "100.00");
            request.put("lines", List.of(Map.of("account", "6800", "gross", "1000.00", "vatRate", 0, "vatAmount", "0")));
            var posted = api.post(url + "/post", request);
            assertThat(posted.status()).as(String.valueOf(posted.code())).isEqualTo(200);
            assertThat(posted.json().get("exchangeRate").decimalValue()).isEqualByComparingTo("10");
            assertThat(posted.json().get("voucher").get("foreignTotal").decimalValue()).isEqualByComparingTo("100");
            // 100 er dollarbeløpet, ikke det som ble trukket i kroner
            assertThat(api.post(url + "/pay", Map.of("date", "2026-01-07", "amount", "100.00")).code()).isEqualTo("PAID_AMOUNT_TOO_FAR");
            assertThat(api.post(url + "/pay", Map.of("date", "2026-01-07", "amount", t[0])).json().get("voucher").get("status").asString()).isEqualTo("PAID");
            try (var c = ownerConnection(); var st = c.createStatement(); var rs = st.executeQuery(
                "SELECT l.account_number, l.debit - l.credit FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id WHERE e.source_type = 'VOUCHER_PAYMENT' AND e.source_id = '"
                    + posted.json().get("voucher").get("id").asString() + "'")) {
                var sums = new java.util.HashMap<String, java.math.BigDecimal>();
                while (rs.next()) sums.put(rs.getString(1), rs.getBigDecimal(2));
                assertThat(sums.get("2400")).isEqualByComparingTo("1000");
                assertThat(sums.get("1920")).isEqualByComparingTo("-" + t[0]);
                if (t[1] == null) assertThat(sums).hasSize(2);
                else assertThat(sums.get(t[1])).isEqualByComparingTo(t[2]);
            }
            assertThat(api.post(url + "/reverse", Map.of("date", "2026-01-08", "reason", "Test")).json().get("voucher").get("status").asString()).isEqualTo("REVERSED");
        }
    }

    @Test
    void norskFakturaKanIkkeBetalesMedEtAnnetBeloep() throws Exception {
        var api = approvedOwner().api();
        var url = ROOT + "/" + api.upload(ROOT, "a.pdf", "application/pdf", pdfWithText("Faktura")).json().get("voucher").get("id").asString();
        var posted = api.post(url + "/post", purchase(addSupplier(api), false, 0)).json().get("voucher");
        var more = posted.get("grossTotal").decimalValue().add(java.math.BigDecimal.ONE);
        assertThat(api.post(url + "/pay", Map.of("date", posted.get("invoiceDate").asString(), "amount", more)).code()).isEqualTo("INVALID_PAID_AMOUNT");
    }

    @Test
    void halvferdigUtkastKanLagresMenIkkeBokfoeres() throws Exception {
        var api = approvedOwner().api();
        var supplier = addSupplier(api);
        var url = ROOT + "/" + api.upload(ROOT, "a.pdf", "application/pdf", pdfWithText("Faktura")).json().get("voucher").get("id").asString();
        var request = purchase(supplier, false, 0);
        var line = new java.util.HashMap<String, Object>();
        line.put("description", "Mobil");
        line.put("account", "");
        line.put("gross", null);
        line.put("vatRate", 25);
        line.put("vatAmount", "0");
        request.put("lines", List.of(line));
        var saved = api.put(url, request);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.json().get("lines").get(0).get("description").asString()).isEqualTo("Mobil");
        assertThat(saved.json().get("lines").get(0).get("account").isNull()).isTrue();
        request.put("version", saved.json().get("version").asInt());
        assertThat(api.post(url + "/post", request).code()).isEqualTo("INVALID_EXPENSE_ACCOUNT");
        line.put("account", "6800");
        assertThat(api.post(url + "/post", request).code()).isEqualTo("INVALID_AMOUNT");
        line.put("account", "9999");
        assertThat(api.put(url, request).code()).as("en ukjent konto godtas heller ikke i et utkast").isEqualTo("INVALID_EXPENSE_ACCOUNT");
    }

    @Test
    void kreditnotaKanIkkeBokfoeresSomKjoep() throws Exception {
        var api = approvedOwner().api();
        var supplier = addSupplier(api);
        var pdf = api.upload(ROOT, "dokument.pdf", "application/pdf", pdfWithText("Kreditnota 55")).json().get("voucher");
        assertThat(pdf.get("kind").asString()).isEqualTo("CREDIT_NOTE");
        var url = ROOT + "/" + pdf.get("id").asString();
        var request = purchase(supplier, false, 0);
        assertThat(api.post(url + "/post", request).code()).isEqualTo("CREDIT_NOTE");
        // Sorteringen av en PDF kan ta feil, og da bestemmer brukeren
        request.put("notCreditNote", true);
        assertThat(api.post(url + "/post", request).status()).isEqualTo(200);

        var ehf = "<CreditNote xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2\"></CreditNote>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var credit = api.upload(ROOT, "k.xml", "application/xml", ehf).json().get("voucher").get("id").asString();
        request.put("invoiceNumber", "K-2");
        assertThat(api.post(ROOT + "/" + credit + "/post", request).code()).as("en EHF-kreditnota er alltid en kreditnota").isEqualTo("CREDIT_NOTE");
    }

    @Test
    void utenAutopilotenLesesBilagetFoerstNaarBrukerenBerOmDet() throws Exception {
        var api = approvedOwner().api();
        byte[] file = pdfWithText("Fakturanr: 881");
        try {
            setFlag("bilagsautopilot", "OFF");
            var uploaded = api.upload(ROOT, "a.pdf", "application/pdf", file).json();
            assertThat(uploaded.get("reading").isNull()).isTrue();
            assertThat(uploaded.get("voucher").get("read").isNull()).isTrue();
        } finally {
            setFlag("bilagsautopilot", "ALL");
        }
        var uploaded = api.upload(ROOT, "b.pdf", "application/pdf", file).json();
        assertThat(uploaded.get("reading").get("fields").get("invoiceNumber").get("value").asString()).isEqualTo("881");
    }

    private static byte[] pdfWithText(String text) throws Exception {
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument(); var out = new java.io.ByteArrayOutputStream()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            doc.addPage(page);
            try (var cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }
}
