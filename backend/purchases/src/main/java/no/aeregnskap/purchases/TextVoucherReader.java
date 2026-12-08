package no.aeregnskap.purchases;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import no.aeregnskap.shared.OrgNumber;

/**
 * Leser felter fra teksten i en PDF eller fra OCR. Regelbasert og forsiktig: et felt fylles bare når teksten
 * gir ett entydig svar, og alt må bekreftes av brukeren. Forstår norske og engelske fakturaer og kvitteringer.
 */
final class TextVoucherReader {
    private static final int MAX_TEXT = 100_000;
    private static final String SEP = "[ \\t]*[:#]?[ \\t]*";
    /** Fakturanummer har alltid et siffer. Ellers er det en ny ledetekst: «Fakturanummer Fakturadato». */
    private static final String REFERENCE = "(?=[^\\s\\d]{0,60}\\d)([\\p{Alnum}][\\p{Alnum}./_-]{0,99})(?=[ \\t]|$)";
    private static final String MONTH = "\\p{L}{3,9}\\.?";
    private static final String DATE = "(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[./-]\\d{1,2}[./-]\\d{4}|\\d{1,2}\\.?[ \\t]+" + MONTH + "[ \\t]+\\d{4}|"
        + MONTH + "[ \\t]+\\d{1,2},?[ \\t]+\\d{4})(?=\\b|$)";
    private static final String ORGANIZATION = "(?:NO[ \\t]*)?(\\d{3}[ \\t]*\\d{3}[ \\t]*\\d{3})(?=[ \\t]*MVA|\\b)";
    static final String MONEY = "([0-9]{1,3}(?:[ .][0-9]{3})+,[0-9]{2}|[0-9]{1,3}(?:[, ][0-9]{3})+\\.[0-9]{2}|[0-9]{1,12}[,.][0-9]{2})";
    private static final String CURRENCY = "(NOK\\.?|kr\\.?|USD|EUR|SEK|DKK|GBP|CHF|\\$|€|£)";
    private static final Pattern FOREIGN = Pattern.compile("(?i)\\b(?:EUR|USD|SEK|DKK|GBP|CHF)\\b|[$€£]");
    private static final String FOREIGN_CODE = "(?:EUR|USD|SEK|DKK|GBP|CHF|[$€£])";
    private static final Pattern FOREIGN_LABEL = Pattern.compile("(?iu)(?:amount (?:due|paid)|total (?:due|amount|paid)|balance due|grand total|invoice total|totalt?|totalsum"
        + "|(?:beløp |sum )?å betale|att betala|at betale|til betaling|gesamtbetrag|zahlbetrag|rechnungsbetrag)\\.?(?: ?\\(?" + FOREIGN_CODE + "\\)?)?(?=[\\s:#.]|$)");
    private static final Pattern FOREIGN_AMOUNT = Pattern.compile("(?iu)((?:" + FOREIGN_CODE + " ?){0,2}" + MONEY.replace("([0-9]{1,3}(?:[ .]", "(?:[0-9]{1,3}(?:[ .]") + "(?: ?" + FOREIGN_CODE + ")?)");
    /** Ordningen for utenlandske selgere som krever inn norsk MVA fra privatpersoner */
    private static final Pattern VOEC = Pattern.compile("(?iu)\\bVOEC\\b");
    /** Svenske og danske fakturaer sier «moms» og «kr» */
    private static final Pattern MOMS = Pattern.compile("(?iu)\\bmoms\\b");
    private static final Pattern NORWEGIAN = Pattern.compile("(?iu)\\b(?:mva|merverdiavgift|NOK)\\b");
    /** Ord som bare står på norske og danske dokumenter, der dagen alltid kommer før måneden */
    private static final Pattern DAY_FIRST_WORDS = Pattern.compile("(?iu)\\b(?:mva|merverdiavgift|bilagsdato|fakturadato|forfallsdato|betalingsfrist)\\b");
    private static final Pattern SLASH_DATE = Pattern.compile("(?<![\\d/])(\\d{1,2})/(\\d{1,2})/\\d{4}(?![\\d/])");
    /** Selskapsformer som avslutter et firmanavn, norske og utenlandske */
    private static final Pattern COMPANY = Pattern.compile("(?mu)^[ \\t]*([\\p{Lu}\\p{N}][\\p{L}\\p{N}&'’ .,-]{1,70}?[ ,]"
        + "(?:AS|ASA|ENK|NUF|SA|GmbH|AG|S\\.L\\.|SL|S\\.A\\.|Ltd\\.?|Limited|Inc\\.?|LLC|AB|ApS|A/S|Oy|B\\.V\\.|BV|SAS|SARL|SRL|S\\.r\\.l\\.|PLC|Corporation|Corp\\.?|Company|Incorporated|LLP|Pty Ltd))(?=[ \\t,•·|@]|$)");
    private static final Pattern RETURN_ADDRESS = Pattern.compile("(?imu)^[ \\t]*retur(?:adresse)?[ \\t]*:[^\\n]*(?:\\n[^\\n]*)?");
    private static final Map<String, Integer> MONTHS = months();

    // Ledetekster og verdier når vi vet hvor på siden teksten står
    private static final Pattern NUMBER_LABEL = label("faktura[ -]*(?:nummer|nr\\b|no\\b)|invoice (?:number|nr\\b|no\\b|#)|rechnungs-?(?:nummer|nr\\b)");
    private static final Pattern RECEIPT_LABEL = label("(?:kvitterings|bilags)-?(?:nummer|nr\\b)|receipt (?:number|no\\b|#)");
    private static final Pattern TITLE = Pattern.compile("(?iu)(?:faktura|invoice) +(\\p{Alpha}{0,6}-?\\d[\\p{Alnum}/_-]{0,39})");
    private static final Pattern NUMBER = Pattern.compile("([\\p{Alnum}][\\p{Alnum}/_-]{0,39})");
    private static final Pattern DATE_LABEL = label("faktura ?dato|invoice date|date of issue|issue date|utstedelsesdato|utstedt(?: dato)?|bilagsdato");
    private static final Pattern PAID_LABEL = label("betalingsdato|kjøpsdato|ordredato|date paid|payment date|kvitteringsdato");
    private static final Pattern DUE_LABEL = label("forfall(?:s ?dato)?\\b|betalingsforfall|betalingsfrist|betales innen|due date|date due|payment due");
    private static final Pattern DAY = Pattern.compile("(?u)(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[./-]\\d{1,2}[./-]\\d{4}|\\d{1,2}\\.\\d{1,2}\\.\\d{2}"
        + "|\\d{1,2}\\.? +\\p{L}{3,9}\\.? +\\d{4}|\\p{L}{3,9}\\.? +\\d{1,2},? +\\d{4})");
    private static final Pattern SHORT_YEAR = Pattern.compile("^(\\d{1,2})\\.(\\d{1,2})\\.(\\d{2})$");
    private static final Pattern BANK_LABEL = label("(?:betales )?(?:til )?(?:bank)?konto(?:nummer|nr\\b)?|bankgiro|bank account");
    private static final Pattern BANK = Pattern.compile("(\\d{4}[. ]?\\d{2}[. ]?\\d{5})");
    private static final Pattern KID_LABEL = label("kid(?:[ -]?(?:nummer|nr\\b))?");
    private static final Pattern KID = Pattern.compile("([0-9][0-9 ]{0,30}[0-9])");
    private static final Pattern ORG_LABEL = label("organisasjons(?:nummer|nr\\b)|org[. ]*nr\\b|foretaksregisteret");
    private static final Pattern ORG = Pattern.compile("(?:NO ?)?(\\d{3} ?\\d{3} ?\\d{3})(?: ?MVA)?");
    private static final Pattern PAY_LABEL = label("(?:(?:sum|beløp|totalt?|totalsum) )?(?:å betale|til betaling)(?: (?:inkl\\.?|inklusive) ?(?:mva|moms|merverdiavgift))?|totalbeløp|fakturabeløp|fakturasum|amount due|total due"
        + "|(?:sum|totalt?|totalsum|beløp) (?:inkl\\.?|inklusive) ?(?:mva|moms|merverdiavgift)");
    private static final Pattern TOTAL_LABEL = label("totalt?\\b|totalsum|grand total");
    private static final Pattern AMOUNT = Pattern.compile("(?iu)(?:(?:NOK|kr)\\.? ?)?" + MONEY + "(?: ?(?:NOK|kr)\\.?)?");

    /** Ledeteksten, med valuta bak hvis den står der («Å betale NOK») */
    private static Pattern label(String words) {
        return Pattern.compile("(?iu)(?:" + words + ")\\.?(?: ?\\(?(?:NOK|kr)\\b\\.?\\)?)?(?=[\\s:#.]|$)");
    }

    private TextVoucherReader() { }

    /** @param buyer kjøperens eget foretak, som aldri er leverandøren */
    static VoucherSuggestion read(PageText page, String source, Buyer buyer) {
        String text = page.plain();
        if (text.length() > MAX_TEXT) {
            return VoucherSuggestion.unavailable(source, "Dokumentet har for mye tekst til avlesing. Fyll inn bilaget manuelt.");
        }
        var fields = new LinkedHashMap<String, VoucherSuggestion.Field>();

        var org = supplierOrg(text, page, buyer);
        boolean norwegian = !"MISSING".equals(org.confidence());
        Boolean monthFirst = monthFirst(text, norwegian || DAY_FIRST_WORDS.matcher(text).find());
        Function<String, String> date = raw -> date(raw, monthFirst);
        var name = field(text, "(?:leverandør|selger|supplier|seller)" + SEP + "([^\\r\\n]{1,200})", String::strip);
        if ("MISSING".equals(name.confidence())) {
            name = companyName(text, page, org.value(), buyer.name());
        }
        fields.put("supplierName", name);
        fields.put("supplierOrg", org);
        fields.put("invoiceNumber", first(
            either(field(text, "(?:faktura[ \\t]*(?:nummer|nr\\.?|-nr\\.?)|faktura(?=[ \\t]*:)|invoice[ \\t]*(?:no\\.?|number|nr\\.?|#)"
                + "|rechnungs?(?:nummer|nr\\.?))" + SEP + REFERENCE, TextVoucherReader::number),
                page.near(NUMBER_LABEL, NUMBER, TextVoucherReader::number)),
            first(either(field(text, "(?:(?:kvitterings|bilags|ordre)(?:nummer|nr\\.?)|receipt[ \\t]*(?:no\\.?|number|#))"
                + SEP + REFERENCE, TextVoucherReader::number),
                page.near(RECEIPT_LABEL, NUMBER, TextVoucherReader::number)),
                // «Faktura 10042» som overskrift
                titleNumber(page))));
        fields.put("invoiceDate", first(
            either(field(text, "(?:faktura[ \\t]*dato|invoice[ \\t]+date|date[ \\t]+of[ \\t]+issue|issue[ \\t]+date|utstedelsesdato|utstedt"
                + "|bilagsdato|rechnungsdatum)" + SEP + DATE, date), page.near(DATE_LABEL, DAY, date)),
            either(field(text, "(?:betalingsdato|kjøpsdato|ordredato|date[ \\t]+paid|payment[ \\t]+date|kvitteringsdato)" + SEP + DATE,
                date), page.near(PAID_LABEL, DAY, date))));
        fields.put("dueDate", either(field(text, "(?:forfallsdato|betalings[ \\t]*forfall|forfall|betalingsfrist|due[ \\t]+date|date[ \\t]+due"
            + "|payment[ \\t]+due)" + SEP + DATE, date), page.near(DUE_LABEL, DAY, date)));
        fields.put("bankAccount", either(field(text, "(?:bankkonto(?:nummer)?|bankkontonr\\.?|kontonummer|kontonr\\.?|konto)" + SEP
            + "(\\d{4}[. \\t]*\\d{2}[. \\t]*\\d{5})\\b", VoucherReference::bank), page.near(BANK_LABEL, BANK, VoucherReference::bank)));
        fields.put("kid", verified(either(field(text, "kid(?:-nummer|nr\\.?)?" + SEP + "([0-9](?:[0-9 ]{0,30})[0-9])\\b", VoucherReference::kid),
            page.near(KID_LABEL, KID, VoucherReference::kid)), source));

        var warnings = new ArrayList<String>();
        List<VoucherSuggestion.Row> rows = List.of();
        var total = total(text);
        boolean foreign = FOREIGN.matcher(text).find();
        var abroad = foreign ? foreignTotal(text, page, total.foreign()) : null;
        if (abroad != null) {
            fields.put("grossTotal", VoucherSuggestion.Field.UNCERTAIN);
            fields.put("currency", new VoucherSuggestion.Field(abroad.currency(), "CHECK"));
            fields.put("foreignTotal", new VoucherSuggestion.Field(abroad.amount(), "CHECK"));
            warnings.add("Fakturaen er på " + abroad.amount().replace('.', ',') + " " + abroad.currency() + ". Totalbeløpet må føres i norske kroner.");
        } else if (!norwegian && MOMS.matcher(text).find() && !NORWEGIAN.matcher(text).find() && !foreign) {
            fields.put("grossTotal", VoucherSuggestion.Field.UNCERTAIN);
            warnings.add("Beløpet kan være i svenske eller danske kroner. Velg valuta og kontroller beløpet.");
        } else if (foreign) {
            fields.put("grossTotal", VoucherSuggestion.Field.UNCERTAIN);
            warnings.add("En utenlandsk valuta er nevnt. Totalbeløpet må kontrolleres og føres i NOK.");
        } else {
            var candidates = new LinkedHashSet<>(total.values());
            candidates.addAll(page.near(PAY_LABEL, AMOUNT, TextVoucherReader::money));
            if (candidates.isEmpty()) candidates.addAll(page.near(TOTAL_LABEL, AMOUNT, TextVoucherReader::money));
            // Norsk MVA forutsetter et norsk org.nr.: svenske og danske fakturaer har også «kr» og 25 %
            var proven = new LinkedHashMap<String, List<VoucherSuggestion.Row>>();
            if (norwegian) {
                for (String amount : candidates) {
                    var found = VatBreakdown.find(page.lines(), new BigDecimal(amount));
                    if (!found.isEmpty()) proven.put(amount, found);
                }
            }
            if (proven.size() == 1 && !total.invalid()) {
                var only = proven.entrySet().iterator().next();
                rows = only.getValue();
                fields.put("grossTotal", verified(new VoucherSuggestion.Field(only.getKey(), "CHECK"), source));
                if (candidates.size() > 1) {
                    fields.put("grossTotal", new VoucherSuggestion.Field(only.getKey(), "CHECK"));
                    warnings.add("Det står flere totalbeløp på bilaget. Kontroller at riktig beløp er valgt.");
                }
            } else {
                fields.put("grossTotal", one(candidates, total.invalid()));
            }
        }
        if (foreign) {
            warnings.add("Kjøp av tjenester fra utlandet kan gi plikt til å beregne norsk MVA selv (snudd avregning). Kontroller med regnskapsfører.");
        }
        if (VOEC.matcher(text).find()) {
            warnings.add("Selgeren bruker VOEC-ordningen. MVA-en på bilaget kan ikke trekkes fra.");
        }
        if (warnings.isEmpty()) {
            warnings.add(rows.isEmpty() ? "Kontroller avleste felter mot originalen. Fyll inn bilagslinjer, kostnadskonto og MVA selv."
                : "Kontroller avleste felter mot originalen, og velg kostnadskonto.");
        }
        return new VoucherSuggestion(source, fields, rows, List.copyOf(warnings));
    }

    /**
     * Foretaket som bruker appen. Står ofte på fakturaen som mottaker.
     *
     * @param suppliers org.nr. til foretakets leverandører, som avgjør når det står flere numre på fakturaen
     */
    record Buyer(String org, String name, Set<String> suppliers) { }

    /** Kontrollsiffer eller regnestykke stemmer. Tekst fra et bilde kan være feil lest, så der må brukeren alltid se selv. */
    private static VoucherSuggestion.Field verified(VoucherSuggestion.Field field, String source) {
        return "CHECK".equals(field.confidence()) && !"OCR".equals(source) ? new VoucherSuggestion.Field(field.value(), "VERIFIED") : field;
    }

    private static VoucherSuggestion.Field one(Set<String> values, boolean invalid) {
        if (invalid || values.size() > 1) return VoucherSuggestion.Field.UNCERTAIN;
        return values.isEmpty() ? VoucherSuggestion.Field.MISSING : new VoucherSuggestion.Field(values.iterator().next(), "CHECK");
    }

    /** Samme felt funnet på to måter. Er svarene ulike, foreslås ingen av dem. */
    private static VoucherSuggestion.Field either(VoucherSuggestion.Field line, Set<String> near) {
        if (near.isEmpty() || "UNCERTAIN".equals(line.confidence())) return line;
        var all = new LinkedHashSet<>(near);
        if (line.value() != null) all.add(line.value());
        return one(all, false);
    }

    private static VoucherSuggestion.Field titleNumber(PageText page) {
        var values = new LinkedHashSet<String>();
        for (String heading : page.headings()) {
            Matcher m = TITLE.matcher(heading);
            if (m.matches()) values.add(m.group(1));
        }
        return one(values, false);
    }

    private static String number(String raw) {
        String value = raw.strip();
        return value.chars().anyMatch(Character::isDigit) ? value : null;
    }

    private record Foreign(String amount, String currency) { }

    private record Total(Set<String> values, boolean invalid, Set<Foreign> foreign) { }

    /** Totalbeløpet med valutaen på samme linje. Står det i utenlandsk valuta, gis beløpet bare som tekst. */
    private static Total total(String text) {
        var pattern = Pattern.compile("(?imu)^[ \\t]*(?:å betale|til betaling|totalbeløp|sum å betale|sum inkl\\.?[ \\t]+mva\\.?"
            + "|totalt? inkl\\.?[ \\t]+mva\\.?|totalt|total|utestående beløp|betalt beløp|beløp å betale|amount due|amount paid|total due)"
            + SEP + "(?:" + CURRENCY + "[ \\t]*)?" + MONEY + "(?:[ \\t]*" + CURRENCY + ")?[ \\t]*$");
        Matcher m = pattern.matcher(text);
        var nok = new LinkedHashSet<String>();
        var foreign = new LinkedHashSet<Foreign>();
        boolean invalid = false;
        while (m.find()) {
            String currency = m.group(1) != null ? m.group(1) : m.group(3);
            String amount = money(m.group(2));
            if (amount == null) {
                invalid = true;
                continue;
            }
            if (currency == null || currency.toLowerCase(Locale.ROOT).startsWith("nok") || currency.toLowerCase(Locale.ROOT).startsWith("kr")) {
                nok.add(amount);
            } else {
                foreign.add(new Foreign(twoDecimals(amount), code(currency)));
            }
        }
        return new Total(nok, invalid, foreign);
    }

    private static String twoDecimals(String amount) {
        return new BigDecimal(amount).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private static String code(String currency) {
        return switch (currency) {
            case "$" -> "USD";
            case "€" -> "EUR";
            case "£" -> "GBP";
            default -> currency.toUpperCase(Locale.ROOT);
        };
    }

    /**
     * Totalen i utenlandsk valuta, når det bare er ett svar. Står beløpet uten valuta, brukes valutaen ellers på fakturaen,
     * så lenge den er den eneste.
     */
    private static Foreign foreignTotal(String text, PageText page, Set<Foreign> fromLines) {
        var codes = new LinkedHashSet<String>();
        Matcher m = FOREIGN.matcher(text);
        while (m.find()) codes.add(code(m.group()));
        String only = codes.size() == 1 && !Pattern.compile("(?iu)\\b(?:NOK|kr)\\b").matcher(text).find() ? codes.iterator().next() : null;
        var found = new LinkedHashSet<>(fromLines);
        for (String value : page.near(FOREIGN_LABEL, FOREIGN_AMOUNT, raw -> foreignAmount(raw, only))) {
            String[] p = value.split(" ");
            found.add(new Foreign(p[0], p[1]));
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private static String foreignAmount(String raw, String only) {
        Matcher currency = FOREIGN.matcher(raw);
        String code = currency.find() ? code(currency.group()) : only;
        Matcher number = Pattern.compile(MONEY).matcher(raw);
        String amount = number.find() ? money(number.group(1)) : null;
        return code == null || amount == null ? null : twoDecimals(amount) + " " + code;
    }

    /**
     * Leverandørens org.nr.: merket med org.nr./organisasjonsnummer eller skrevet som «NO 999 999 999 MVA».
     * Kjøperens eget nummer står ofte på fakturaen og hoppes over.
     */
    private static VoucherSuggestion.Field supplierOrg(String text, PageText page, Buyer buyer) {
        var values = new LinkedHashSet<String>();
        for (var regex : List.of(
                "(?iu)\\b(?:organisasjonsnummer|organisasjonsnr\\.?|org[ .]*nr\\.?|organnr\\.?|foretaksregisteret)" + SEP + ORGANIZATION,
                "(?u)(?<!\\d)(\\d{3}[ \\t]?\\d{3}[ \\t]?\\d{3})[ \\t]*MVA\\b")) {
            Matcher m = Pattern.compile(regex).matcher(text);
            while (m.find()) {
                OrgNumber.normalize(m.group(1)).filter(o -> !o.equals(buyer.org())).ifPresent(values::add);
            }
        }
        page.near(ORG_LABEL, ORG, v -> OrgNumber.normalize(v).orElse(null)).stream().filter(o -> !o.equals(buyer.org())).forEach(values::add);
        var known = values.stream().filter(buyer.suppliers()::contains).toList();
        return one(known.size() == 1 ? Set.of(known.getFirst()) : values, false);
    }

    /**
     * Firmanavnet som står ved leverandørens org.nr., ellers den første linjen som begynner med et firmanavn med selskapsform,
     * f.eks. «Hetzner Online GmbH». Navnet øverst kan være mottakeren eller returadressen til et inkassoselskap.
     */
    private static VoucherSuggestion.Field companyName(String text, PageText page, String org, String buyer) {
        if (org != null) {
            var names = new LinkedHashMap<String, String>();
            for (String near : page.around(org)) {
                Matcher m = COMPANY.matcher(near);
                if (m.find() && (buyer == null || !m.group(1).strip().equalsIgnoreCase(buyer.strip()))) {
                    names.putIfAbsent(m.group(1).strip().toLowerCase(Locale.ROOT), m.group(1).strip());
                }
            }
            if (names.size() == 1) return new VoucherSuggestion.Field(names.values().iterator().next(), "CHECK");
        }
        Matcher m = COMPANY.matcher(RETURN_ADDRESS.matcher(text).replaceAll(""));
        while (m.find()) {
            String name = m.group(1).strip();
            if (buyer == null || !name.equalsIgnoreCase(buyer.strip())) return new VoucherSuggestion.Field(name, "CHECK");
        }
        return VoucherSuggestion.Field.MISSING;
    }

    private static VoucherSuggestion.Field first(VoucherSuggestion.Field preferred, VoucherSuggestion.Field fallback) {
        return "MISSING".equals(preferred.confidence()) ? fallback : preferred;
    }

    private static VoucherSuggestion.Field field(String text, String regex, Function<String, String> clean) {
        var pattern = Pattern.compile("(?imu)^[ \\t]*" + regex);
        var matches = pattern.matcher(text);
        var values = new LinkedHashSet<String>();
        boolean invalid = false;
        while (matches.find()) {
            var value = clean.apply(matches.group(1));
            if (value == null || value.isBlank()) invalid = true;
            else values.add(value);
            if (values.size() > 1) break;
        }
        return one(values, invalid);
    }

    /**
     * Om 12/01/2026 betyr 1. desember ({@code true}) eller 12. januar ({@code false}). En annen dato på fakturaen kan avgjøre det.
     * {@code null}: kan ikke vite, og da skal datoen stå tom.
     */
    private static Boolean monthFirst(String text, boolean dayFirst) {
        boolean us = false;
        boolean european = false;
        Matcher m = SLASH_DATE.matcher(text);
        while (m.find()) {
            us |= Integer.parseInt(m.group(2)) > 12;
            european |= Integer.parseInt(m.group(1)) > 12;
        }
        if (us != european) return us;
        return dayFirst && !us ? Boolean.FALSE : null;
    }

    private static String date(String raw, Boolean monthFirst) {
        Matcher m = SLASH_DATE.matcher(raw.strip());
        if (!m.matches() || Boolean.FALSE.equals(monthFirst)) return date(raw);
        int first = Integer.parseInt(m.group(1));
        int second = Integer.parseInt(m.group(2));
        if (monthFirst == null && first <= 12 && second <= 12 && first != second) return null;
        boolean swap = monthFirst == null ? second > 12 : monthFirst;
        String year = raw.strip().substring(raw.strip().length() - 4);
        return date(swap ? second + "." + first + "." + year : first + "." + second + "." + year);
    }

    /** Tall-datoer som før, og datoer med månedsnavn: «1. desember 2026», «1. des. 2026», «Nov 01 2026», «December 1, 2026» */
    static String date(String raw) {
        String numeric = VoucherReference.date(SHORT_YEAR.matcher(raw.strip()).replaceFirst("$1.$2.20$3"));
        if (numeric != null) return numeric;
        Matcher dayFirst = Pattern.compile("(?u)(\\d{1,2})\\.?[ \\t]+(\\p{L}{3,9})\\.?[ \\t]+(\\d{4})").matcher(raw.strip());
        Matcher monthFirst = Pattern.compile("(?u)(\\p{L}{3,9})\\.?[ \\t]+(\\d{1,2}),?[ \\t]+(\\d{4})").matcher(raw.strip());
        String day;
        String month;
        String year;
        if (dayFirst.matches()) {
            day = dayFirst.group(1);
            month = dayFirst.group(2);
            year = dayFirst.group(3);
        } else if (monthFirst.matches()) {
            day = monthFirst.group(2);
            month = monthFirst.group(1);
            year = monthFirst.group(3);
        } else {
            return null;
        }
        Integer m = MONTHS.get(month.toLowerCase(Locale.ROOT));
        return m == null ? null : VoucherReference.date(String.format("%02d.%02d.%s", Integer.parseInt(day), m, year));
    }

    private static Map<String, Integer> months() {
        var map = new java.util.HashMap<String, Integer>();
        String[][] names = {
            {"januar", "january", "jan"}, {"februar", "february", "feb"}, {"mars", "march", "mar"}, {"april", "apr"},
            {"mai", "may"}, {"juni", "june", "jun"}, {"juli", "july", "jul"}, {"august", "aug"},
            {"september", "sep", "sept"}, {"oktober", "october", "okt", "oct"}, {"november", "nov"}, {"desember", "december", "des", "dec"}};
        for (int i = 0; i < names.length; i++) {
            for (String n : names[i]) map.put(n, i + 1);
        }
        return Map.copyOf(map);
    }

    static String money(String raw) {
        String value = raw.toLowerCase(Locale.ROOT).replace(" ", "");
        if (value.lastIndexOf(',') > value.lastIndexOf('.')) value = value.replace(".", "").replace(',', '.');
        else value = value.replace(",", "");
        var amount = new BigDecimal(value);
        return amount.signum() > 0 && amount.precision() <= 14 ? amount.toPlainString() : null;
    }
}
