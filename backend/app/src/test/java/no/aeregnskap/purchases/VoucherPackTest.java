package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * 60 oppdiktede norske fakturaer med kjent fasit: seks oppsett med ti leverandører hver, med ulike ledetekster, datoer og
 * beløp. Et felt skal være riktig eller tomt. Et galt forslag er verre enn et tomt felt.
 */
class VoucherPackTest {

    private static final String[] NAMES = {"Fjordkraft Test AS", "Nordlys Mobil AS", "Byggmester Eksempel AS", "Papir & Kontor AS", "Regnskapsdata Norge AS",
        "Vestlandet Transport AS", "Skiltmakeren ENK", "Forsikringshuset ASA", "Renhold Øst AS", "Verktøybua AS"};
    private static final String[] NUMBER = {"Fakturanummer", "Fakturanr.", "Faktura nr.", "Faktura nr", "Fakturanr"};
    private static final String[] DATED = {"Fakturadato", "Fakturadato:", "Faktura dato", "Utstedt", "Bilagsdato"};
    private static final String[] DUE = {"Forfallsdato", "Betalingsfrist", "Forfall", "Forfallsdato:", "Betales innen"};
    private static final String[] BANK = {"Kontonummer", "Til konto", "Bankkonto", "Kontonr.", "Betales til konto"};
    private static final String[] PAY = {"Å betale", "Beløp å betale", "Å betale (NOK)", "Sum å betale", "Å betale inkl. mva."};
    private static final String[] DATES = {"dd.MM.yyyy", "d. MMMM yyyy", "dd.MM.yy", "dd/MM/yyyy", "yyyy-MM-dd"};

    private final VoucherReader reader = new VoucherReader(new VoucherOcr(false));

    @Test
    void feltErRiktigeEllerTomme() throws Exception {
        var random = new Random(20261208);
        var wrong = new ArrayList<String>();
        var empty = new ArrayList<String>();
        int count = 0;
        // Med -Dregnskap.test.skriv=/mappe lagres PDF-ene og en fasit, så de kan prøves i appen
        String folder = System.getProperty("regnskap.test.skriv");
        var answers = new StringBuilder("\uFEFFfil;leverandør;org.nr.;fakturanummer;fakturadato;forfall;konto;KID;sum;mva\n");
        for (int layout = 0; layout < 6; layout++) {
            for (int i = 0; i < NAMES.length; i++) {
                var invoice = invoice(i, random);
                String cells = cells(layout, (i + layout) % 5, invoice);
                byte[] pdf = VoucherLayoutTest.pdf(cells);
                if (folder != null) {
                    String file = "faktura-%d%d.pdf".formatted(layout + 1, i);
                    Files.write(Path.of(folder, file), pdf);
                    answers.append(file).append(';').append(String.join(";", invoice.facts().values())).append(';').append(invoice.vat()).append('\n');
                }
                var read = reader.read("application/pdf", "dokument.pdf", pdf,
                    new VoucherReader.Settings(new TextVoucherReader.Buyer("999000053", "Testkjøper ENK", Set.of()), false, true), Duration.ofSeconds(20));
                String where = "oppsett " + layout + ", " + NAMES[i] + ": ";
                assertThat(read.kind()).as(where).isEqualTo(VoucherKind.INVOICE);
                for (var fact : invoice.facts().entrySet()) {
                    count++;
                    String value = read.value(fact.getKey());
                    if (value == null) empty.add(where + fact.getKey());
                    else if (!Objects.equals(value, fact.getValue())) wrong.add(where + fact.getKey() + " = " + value + ", skal være " + fact.getValue());
                }
                count++;
                if (read.lines().isEmpty()) empty.add(where + "mva");
                else if (read.lines().size() != 1 || read.lines().getFirst().vatRate() != invoice.rate()
                    || read.lines().getFirst().vatAmount().compareTo(invoice.vat()) != 0) wrong.add(where + "mva = " + read.lines());
            }
        }
        if (folder != null) Files.writeString(Path.of(folder, "fasit.csv"), answers);
        System.out.printf("Testpakke: %d felt, %d riktige, %d tomme, %d gale%n", count, count - empty.size() - wrong.size(), empty.size(), wrong.size());
        assertThat(wrong).as("gale forslag").isEmpty();
        assertThat(empty.size()).as("tomme felt: %s", empty).isLessThanOrEqualTo(count / 50);
    }

    private record Invoice(Map<String, String> facts, BigDecimal net, BigDecimal vat, int rate) { }

    private static Invoice invoice(int i, Random random) {
        int rate = new int[] {25, 25, 25, 15, 12}[random.nextInt(5)];
        var net = BigDecimal.valueOf(5_000 + random.nextInt(4_000_000), 2);
        var vat = net.multiply(BigDecimal.valueOf(rate)).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        var date = LocalDate.of(2026, 1, 1).plusDays(random.nextInt(330));
        var facts = new LinkedHashMap<String, String>();
        facts.put("supplierName", NAMES[i]);
        facts.put("supplierOrg", org(random));
        facts.put("invoiceNumber", (i % 3 == 0 ? "F-" : "") + (10_000 + random.nextInt(900_000)));
        facts.put("invoiceDate", date.toString());
        facts.put("dueDate", date.plusDays(14).toString());
        facts.put("bankAccount", account(random));
        facts.put("kid", kid(random));
        facts.put("grossTotal", net.add(vat).toPlainString());
        return new Invoice(facts, net, vat, rate);
    }

    /** Hver linje er «x y tekst». Mottakeren er et AS, så navnet kan forveksles med leverandøren. */
    private static String cells(int layout, int v, Invoice f) {
        var facts = f.facts();
        var format = DateTimeFormatter.ofPattern(DATES[v], Locale.forLanguageTag("nb"));
        String name = facts.get("supplierName");
        String org = facts.get("supplierOrg");
        String spaced = org.substring(0, 3) + " " + org.substring(3, 6) + " " + org.substring(6);
        String bank = facts.get("bankAccount");
        bank = v % 2 == 0 ? bank.substring(0, 4) + "." + bank.substring(4, 6) + "." + bank.substring(6) : bank.substring(0, 4) + " " + bank.substring(4, 6) + " " + bank.substring(6);
        String number = facts.get("invoiceNumber");
        String date = LocalDate.parse(facts.get("invoiceDate")).format(format);
        String due = LocalDate.parse(facts.get("dueDate")).format(format);
        String kid = facts.get("kid");
        String total = money(new BigDecimal(facts.get("grossTotal")), v);
        String net = money(f.net(), v);
        String vat = money(f.vat(), v);
        String buyer = "40 130 Mottakeren Handel AS\n40 144 Storgata 12\n40 158 0155 Oslo\n";
        String sums = "320 420 Sum eks. mva\n470 420 " + net + "\n320 435 MVA " + f.rate() + " %\n470 435 " + vat + "\n320 455 " + PAY[v] + "\n470 455 " + total + "\n";
        String items = "40 330 Beskrivelse\n320 330 Antall\n470 330 Beløp\n40 345 Levert i perioden\n320 345 1\n470 345 " + net + "\n";
        return switch (layout) {
            // Opplysninger til høyre, org.nr. i bunnen
            case 0 -> "400 50 FAKTURA\n40 50 " + name + "\n" + buyer + pair(340, 130, NUMBER[v], number) + pair(340, 144, "Kundenr.", "70123")
                + pair(340, 158, DATED[v], date) + pair(340, 172, DUE[v], due) + items + sums + pair(40, 600, BANK[v], bank) + pair(40, 614, "KID", kid)
                + "40 800 " + name + "  Foretaksregisteret NO " + spaced + " MVA\n";
            // Returadresse til et inkassoselskap øverst, og betalingsboks med verdiene under
            case 1 -> "150 40 Retur: Innkreving Norge AS\n150 52 Postboks 20\n400 50 FAKTURA\n" + buyer + pair(340, 120, NUMBER[v], number) + pair(340, 134, DATED[v], date)
                + "60 220 " + DUE[v] + "\n180 220 " + BANK[v] + "\n310 220 KID\n430 220 " + PAY[v] + "\n60 236 " + due + "\n180 236 " + bank + "\n310 236 " + kid + "\n430 236 " + total + "\n"
                + items + "320 420 Mva-pliktig\n470 420 " + net + "\n320 435 Mva " + f.rate() + " %\n470 435 " + vat + "\n40 800 " + name + " Postboks 1 0403 Oslo Foretaksregisteret NO" + org + "MVA\n";
            // Overskrifter på én rad og verdier på neste
            case 2 -> "40 50 " + name + "\n40 64 Org.nr. " + spaced + "\n40 90 Faktura\n" + buyer + "40 200 " + NUMBER[v] + "\n170 200 " + DATED[v] + "\n300 200 " + DUE[v] + "\n430 200 Vår ref.\n40 214 "
                + number + "\n170 214 " + date + "\n300 214 " + due + "\n430 214 Kari\n" + items + sums + "40 700 " + BANK[v] + ": " + bank + "\n40 714 KID: " + kid + "\n";
            // Alt som «ledetekst: verdi» på samme linje
            case 3 -> "40 50 " + name + "\n40 64 Org.nr: " + org + " MVA\n" + buyer + "40 200 " + NUMBER[v] + ": " + number + "\n40 214 " + DATED[v].replace(":", "") + ": " + date + "\n40 228 "
                + DUE[v].replace(":", "") + ": " + due + "\n40 242 " + BANK[v] + ": " + bank + "\n40 256 KID: " + kid + "\n" + items + sums;
            // Leverandørens blokk til høyre, mottakeren først på siden, MVA i tabell og purretekst nederst
            case 4 -> "40 50 Mottakeren Handel AS\n40 64 Storgata 12\n40 78 0155 Oslo\n340 120 " + name + "\n" + pair(340, 134, "Org.nr.:", "NO" + org + "MVA") + pair(340, 148, "Telefon:", "21 00 00 00")
                + "340 90 FAKTURA\n" + pair(340, 180, NUMBER[v], number) + pair(340, 194, DATED[v], date) + pair(340, 208, DUE[v], due) + items
                + "40 420 Sats\n170 420 Grunnlag\n300 420 MVA\n430 420 Sum\n40 434 " + f.rate() + " %\n170 434 " + net + "\n300 434 " + vat + "\n430 434 " + total + "\n320 470 " + PAY[v] + "\n470 470 " + total
                + "\n" + pair(40, 600, BANK[v], bank) + pair(40, 614, "KID", kid) + "40 780 Ved forsinket betaling sendes purring med purregebyr og forsinkelsesrente.\n";
            // Betalingsslipp nederst som gjentar beløp, forfall og konto
            default -> "40 50 " + name + "\n400 50 Faktura\n" + buyer + pair(340, 130, NUMBER[v], number) + pair(340, 144, DATED[v], date) + pair(340, 158, DUE[v], due) + items + sums
                + pair(40, 520, "Organisasjonsnummer", spaced) + "40 660 Kvittering innbetalt til konto\n40 690 " + BANK[v] + "\n200 690 Beløp å betale\n360 690 Betalingsfrist\n40 704 " + bank + "\n200 704 " + total
                + "\n360 704 " + due + "\n40 740 KID-nummer\n40 754 " + kid + "\n";
        };
    }

    private static String pair(int x, int y, String label, String value) {
        return x + " " + y + " " + label + "\n" + (x + 130) + " " + y + " " + value + "\n";
    }

    private static String money(BigDecimal value, int v) {
        String plain = String.format(Locale.ROOT, "%,.2f", value);
        return switch (v % 3) {
            case 0 -> plain.replace(',', ' ').replace('.', ',');
            case 1 -> plain.replace(",", "").replace('.', ',');
            default -> plain.replace(',', 'x').replace('.', ',').replace('x', '.');
        };
    }

    /** Tilfeldige numre i serien som er satt av til test, med gyldig kontrollsiffer */
    private static String org(Random random) {
        while (true) {
            String base = "9990" + String.format("%04d", random.nextInt(10_000));
            int[] w = {3, 2, 7, 6, 5, 4, 3, 2};
            int sum = 0;
            for (int i = 0; i < 8; i++) sum += (base.charAt(i) - '0') * w[i];
            int check = (11 - sum % 11) % 11;
            if (check < 10 && !(base + check).equals("999000053")) return base + check;
        }
    }

    private static String account(Random random) {
        while (true) {
            String value = "1234" + String.format("%07d", random.nextInt(10_000_000));
            if (VoucherReference.bank(value) != null) return value;
        }
    }

    private static String kid(Random random) {
        while (true) {
            String value = "00" + (100_000_000L + random.nextInt(900_000_000));
            if (VoucherReference.kid(value) != null) return value;
        }
    }

    @Test
    void bareNullerErIkkeEnReferanse() {
        assertThat(List.of("0000000000", "00000000000")).allSatisfy(zeros -> assertThat(VoucherReference.kid(zeros)).isNull());
        assertThat(VoucherReference.bank("00000000000")).isNull();
    }
}
