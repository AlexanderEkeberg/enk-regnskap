package no.aeregnskap.invoicing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.LayerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.util.Matrix;

import no.aeregnskap.shared.VatCode;

/**
 * Faktura og kreditnota som PDF med opplysningene bokføringsforskriften § 5-1-1 krever:
 * nummer og dato, selger og kjøper (navn, adresse, org.nr., «MVA» når selger er registrert), leveringsdato,
 * ytelsens art og omfang, vederlag med MVA spesifisert per sats, og forfallsdato.
 */
final class InvoicePdf {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final float MARGIN = 50;
    private static final float WIDTH = PDRectangle.A4.getWidth();
    private static final float RIGHT = WIDTH - MARGIN;

    private InvoicePdf() {
    }

    static byte[] render(IssuedInvoice inv) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            boolean credit = "CREDIT_NOTE".equals(inv.kind());
            String title = (credit ? "Kreditnota " : "Faktura ") + inv.number();
            PDDocumentInformation info = doc.getDocumentInformation();
            info.setTitle(title);
            info.setAuthor(inv.seller().name());
            new Writer(doc, inv, credit).write();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    static String filename(IssuedInvoice inv) {
        return ("CREDIT_NOTE".equals(inv.kind()) ? "kreditnota-" : "faktura-") + inv.number() + ".pdf";
    }

    /** «1 234,50». Beløpene kommer ferdig avrundet fra databasen; her formateres de bare. */
    static String amount(BigDecimal value) {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.of("nb", "NO"));
        symbols.setGroupingSeparator(' ');
        symbols.setDecimalSeparator(',');
        symbols.setMinusSign('-');
        DecimalFormat format = new DecimalFormat("#,##0.00", symbols);
        return format.format(value);
    }

    static String quantity(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString().replace('.', ',');
    }

    /** «1 time», men «10 timer» og «1,5 timer» */
    static String unit(BigDecimal quantity, String unit) {
        if (quantity.compareTo(BigDecimal.ONE) == 0) {
            return unit;
        }
        return switch (unit) {
            case "time" -> "timer";
            case "måned" -> "måneder";
            case "dag" -> "dager";
            default -> unit;
        };
    }

    static String org(String org) {
        return org == null || org.length() != 9 ? String.valueOf(org) : org.substring(0, 3) + " " + org.substring(3, 6) + " " + org.substring(6);
    }

    private static final class Writer {
        private final PDDocument doc;
        private final IssuedInvoice inv;
        private final boolean credit;
        private final boolean vat;
        private final List<PDPageContentStream> streams = new ArrayList<>();
        private PDPageContentStream cs;
        private float y;
        /** Fargen på tittel, kolonneoverskrift og sumstrek. Uten valgt farge: svart og grått som før. */
        private final java.awt.Color accent;
        private final java.awt.Color band;
        private final PDImageXObject logo;
        private final InvoiceLayout layout;
        private final PDFormXObject letterhead;
        private final PDFont regular;
        private final PDFont bold;
        private final float bottomOffset;
        private final float rowHeight;
        /** Fra siste tekstlinje i en varelinje til første i den neste. Streken står {@link #ruleAbove} over teksten. */
        private final float rowStep;
        private final float ruleAbove;
        private boolean firstRow;
        private final boolean discounts;

        Writer(PDDocument doc, IssuedInvoice inv, boolean credit) throws IOException {
            this.doc = doc;
            this.inv = inv;
            this.credit = credit;
            this.vat = inv.seller().vatRegistered();
            this.discounts = inv.lines().stream().anyMatch(IssuedInvoice.Line::hasDiscount);
            String c = inv.seller().accentColor();
            this.accent = c == null ? java.awt.Color.BLACK : java.awt.Color.decode(c);
            this.band = c == null ? new java.awt.Color(242, 242, 242) : mix(accent, 0.12f);
            this.layout = inv.seller().layout();
            this.letterhead = letterhead(doc, inv.seller().letterheadPdf());
            this.regular = new PDType1Font(switch (layout.font()) {
                case SANS -> Standard14Fonts.FontName.HELVETICA;
                case SERIF -> Standard14Fonts.FontName.TIMES_ROMAN;
                case MONO -> Standard14Fonts.FontName.COURIER;
            });
            this.bold = new PDType1Font(switch (layout.font()) {
                case SANS -> Standard14Fonts.FontName.HELVETICA_BOLD;
                case SERIF -> Standard14Fonts.FontName.TIMES_BOLD;
                case MONO -> Standard14Fonts.FontName.COURIER_BOLD;
            });
            this.bottomOffset = letterhead == null ? 0 : mm(layout.bottom());
            this.rowHeight = layout.template() == InvoiceLayout.Template.COMPACT ? 11 : 12;
            this.rowStep = layout.template() == InvoiceLayout.Template.COMPACT ? 13 : 16;
            this.ruleAbove = layout.template() == InvoiceLayout.Template.COMPACT ? 9.5f : 11;
            byte[] png = letterhead == null ? inv.seller().logoPng() : null;
            this.logo = png == null ? null : PDImageXObject.createFromByteArray(doc, png, "logo");
        }

        private static PDFormXObject letterhead(PDDocument target, byte[] bytes) throws IOException {
            if (bytes == null) {
                return null;
            }
            try (PDDocument source = Loader.loadPDF(bytes)) {
                return new LayerUtility(target).importPageAsForm(source, 0);
            }
        }

        private static float mm(int mm) {
            return mm * 72f / 25.4f;
        }

        /** {@code share} av fargen blandet med hvitt */
        private static java.awt.Color mix(java.awt.Color c, float share) {
            return new java.awt.Color(Math.round(255 - (255 - c.getRed()) * share), Math.round(255 - (255 - c.getGreen()) * share),
                Math.round(255 - (255 - c.getBlue()) * share));
        }

        /** Høyden på betalingsinformasjonen nederst på siste side, over bunnlinjen */
        private static final float PAYMENT_TOP = 196;
        private float firstPageSideY;

        void write() throws IOException {
            newPage();
            header();
            note();
            lineHeader();
            for (IssuedInvoice.Line line : inv.lines()) {
                line(line);
            }
            totals();
            payment();
            for (int i = 0; i < streams.size(); i++) {
                PDPageContentStream s = streams.get(i);
                footer(s);
                float sideY = i == 0 ? firstPageSideY : PDRectangle.A4.getHeight() - MARGIN + 6;
                text(s, regular, 8.5f, C_RIGHT, sideY, "Side " + (i + 1) + " av " + streams.size());
                s.close();
            }
        }

        private void newPage() throws IOException {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            cs = new PDPageContentStream(doc, page);
            streams.add(cs);
            float height = PDRectangle.A4.getHeight();
            y = height - MARGIN;
            if (letterhead != null) {
                cs.saveGraphicsState();
                cs.drawForm(letterhead);
                cs.restoreGraphicsState();
                float left = mm(layout.left());
                float top = height - mm(layout.top());
                float width = WIDTH - left - mm(layout.right());
                // Hold fakturateksten lesbar selv om brevarket har grafikk mellom margene.
                cs.setNonStrokingColor(1f);
                cs.addRect(left, bottomOffset, width, top - bottomOffset);
                cs.fill();
                cs.setNonStrokingColor(0f);
                float scale = width / (RIGHT - MARGIN);
                cs.transform(new Matrix(scale, 0, 0, 1, left - MARGIN * scale, 0));
                y = top - 26;
            }
            if (streams.size() > 1) {
                y -= 20;
            }
        }

        /** Høyre kolonne starter her: tittel, selger, referanser og datoer */
        private static final float C_RIGHT = 315;

        private void rule(PDPageContentStream s, float x1, float x2, float at, float gray) throws IOException {
            s.setStrokingColor(gray);
            s.setLineWidth(0.75f);
            s.moveTo(x1, at);
            s.lineTo(x2, at);
            s.stroke();
            s.setLineWidth(1f);
        }

        private void header() throws IOException {
            IssuedInvoice.Seller s = inv.seller();
            float top = y;
            float left = top;
            float rightTop = top;
            if (layout.template() == InvoiceLayout.Template.MODERN) {
                cs.setNonStrokingColor(band);
                cs.addRect(C_RIGHT - 6, top - 9, RIGHT - C_RIGHT + 6, 32);
                cs.fill();
                cs.setNonStrokingColor(0f);
            }
            if (logo != null) {
                // Logoen øverst, høyst 200 x 75 pt, med samme høyde-bredde-forhold
                float scale = Math.min(200f / logo.getWidth(), 75f / logo.getHeight());
                float w = logo.getWidth() * scale;
                float h = logo.getHeight() * scale;
                if (layout.logoRight()) {
                    cs.drawImage(logo, RIGHT - w, top + 14 - h, w, h);
                    rightTop = top - h - 10;
                    text(cs, bold, 14, MARGIN, top, s.name());
                    left = top - 34;
                } else {
                    cs.drawImage(logo, MARGIN, top + 14 - h, w, h);
                    left = top - h - 26;
                }
            } else {
                List<String> name = wrap(s.name(), bold, 14, C_RIGHT - MARGIN - 20);
                for (String l : name) {
                    text(cs, bold, 14, MARGIN, left, l);
                    left -= 17;
                }
                left -= 22;
            }

            // Kjøper øverst til venstre, der vinduskonvolutten viser adressen
            text(cs, bold, 11, MARGIN, left, inv.customerName());
            left -= 14;
            if (inv.customerAddress() != null) {
                text(cs, regular, 9.5f, MARGIN, left, inv.customerAddress());
                left -= 13;
            }
            if (inv.customerOrgNumber() != null) {
                text(cs, regular, 9.5f, MARGIN, left, "Org.nr. " + org(inv.customerOrgNumber()));
                left -= 13;
            }

            // Høyre kolonne
            float r = rightTop;
            firstPageSideY = r;
            cs.setNonStrokingColor(accent);
            textRight(cs, bold, 20, RIGHT, r, credit ? "KREDITNOTA" : "FAKTURA");
            cs.setNonStrokingColor(0f);
            rule(cs, C_RIGHT, RIGHT, r - 7, 0.55f);
            r -= 24;
            for (String l : wrap(s.name(), bold, 11, RIGHT - C_RIGHT)) {
                text(cs, bold, 11, C_RIGHT, r, l);
                r -= 14;
            }
            IssuedInvoice.Address a = s.postalAddress();
            if (a != null && !a.isEmpty()) {
                text(cs, regular, 9.5f, C_RIGHT, r, a.line());
                r -= 13;
                text(cs, regular, 9.5f, C_RIGHT, r, (a.postalCode() == null ? "" : a.postalCode() + " ")
                    + (a.city() == null ? "" : a.city().toUpperCase(Locale.ROOT)));
                r -= 13;
            } else if (s.address() != null) {
                text(cs, regular, 9.5f, C_RIGHT, r, s.address());
                r -= 13;
            }
            rule(cs, C_RIGHT, RIGHT, r + 4, 0.75f);
            r -= 12;

            Map<String, String> refs = new LinkedHashMap<>();
            if (s.ourReference() != null) {
                refs.put("Vår ref.", s.ourReference());
            }
            if (inv.buyerReference() != null) {
                refs.put("Deres ref.", inv.buyerReference());
            }
            refs.put("Leveringsdato", date(inv.deliveryDate() == null ? inv.issueDate() : inv.deliveryDate()));
            // Tid og sted for levering (bokføringsforskriften § 5-1-1 nr. 5). Uten eget sted gjelder kundens adresse.
            String place = inv.deliveryPlace() != null ? inv.deliveryPlace() : inv.customerAddress();
            if (place != null) {
                refs.put("Leveringssted", place);
            }
            if (credit) {
                refs.put("Gjelder faktura", inv.creditsNumber());
                if (inv.creditReason() != null) {
                    refs.put("Årsak", inv.creditReason());
                }
            }
            for (var e : refs.entrySet()) {
                List<String> lines = wrap(e.getKey() + ": " + e.getValue(), regular, 9, RIGHT - C_RIGHT);
                for (String l : lines) {
                    text(cs, regular, 9, C_RIGHT, r, l);
                    r -= 12;
                }
            }
            rule(cs, C_RIGHT, RIGHT, r + 3, 0.75f);
            r -= 14;

            float value = C_RIGHT + 90;
            text(cs, regular, 10, C_RIGHT, r, credit ? "Kreditnotanr.:" : "Fakturanr.:");
            text(cs, bold, 10, value, r, inv.number());
            r -= 14;
            text(cs, regular, 10, C_RIGHT, r, credit ? "Dato:" : "Fakturadato:");
            text(cs, regular, 10, value, r, date(inv.issueDate()));
            r -= 14;
            if (!credit) {
                text(cs, regular, 10, C_RIGHT, r, "Forfallsdato:");
                text(cs, bold, 10, value, r, date(inv.dueDate()));
                r -= 14;
            }
            y = Math.min(left, r) - 22;
        }

        /** Beskjed til mottakeren, over linjene */
        private void note() throws IOException {
            if (inv.note() == null) {
                return;
            }
            for (String l : wrap(inv.note(), regular, 9.5f, RIGHT - MARGIN)) {
                text(cs, regular, 9.5f, MARGIN, y, l);
                y -= 13;
            }
            y -= 12;
        }

        // Kolonner: beskrivelse | pris | antall | (rabatt) | (MVA) | beløp. Tallene står til høyre, så beskrivelsen får mest plass.
        // Rabatt vises bare når en linje har rabatt, og MVA bare når selger er registrert.
        private static final float C_VAT = 448;

        private float cDiscount() {
            return vat ? 436 : 470;
        }

        private float cQty() {
            return discounts ? cDiscount() - 46 : cDiscount();
        }

        private float cPrice() {
            return cQty() - 74;
        }

        private void lineHeader() throws IOException {
            if (layout.template() == InvoiceLayout.Template.MODERN) {
                cs.setNonStrokingColor(band);
                cs.addRect(MARGIN, y - 6, RIGHT - MARGIN, 18);
                cs.fill();
                cs.setNonStrokingColor(0f);
            }
            text(cs, bold, 8.5f, MARGIN, y, "BESKRIVELSE");
            textRight(cs, bold, 8.5f, cPrice(), y, "PRIS");
            textRight(cs, bold, 8.5f, cQty(), y, "ANTALL");
            if (discounts) {
                textRight(cs, bold, 8.5f, cDiscount(), y, "RABATT");
            }
            if (vat) {
                text(cs, bold, 8.5f, C_VAT, y, "MVA");
            }
            textRight(cs, bold, 8.5f, RIGHT, y, "BELØP");
            cs.setStrokingColor(accent == java.awt.Color.BLACK ? new java.awt.Color(140, 140, 140) : accent);
            cs.setLineWidth(1f);
            cs.moveTo(MARGIN, y - 6);
            cs.lineTo(RIGHT, y - 6);
            cs.stroke();
            y -= 19;
            firstRow = true;
        }

        private void line(IssuedInvoice.Line l) throws IOException {
            List<String> wrapped = wrap(l.description(), regular, 9.5f, cPrice() - 60 - MARGIN);
            if (y - wrapped.size() * rowHeight < 110 + bottomOffset) {
                newPage();
                lineHeader();
            }
            if (!firstRow) {
                rule(cs, MARGIN, RIGHT, y + ruleAbove, 0.88f);
            }
            firstRow = false;
            textRight(cs, regular, 9.5f, cPrice(), y, amount(l.unitPrice()));
            textRight(cs, regular, 9.5f, cQty(), y, quantity(l.quantity()) + " " + unit(l.quantity(), l.unit()));
            if (discounts) {
                textRight(cs, regular, 9.5f, cDiscount(), y, l.hasDiscount() ? quantity(l.discountPercent()) + " %" : "");
            }
            if (vat) {
                text(cs, regular, 9.5f, C_VAT, y, VatCode.fromCode(l.vatCode())
                    .map(c -> c == VatCode.EXEMPT ? c.label() : quantity(c.ratePercent()) + " %").orElse(l.vatCode()));
            }
            textRight(cs, regular, 9.5f, RIGHT, y, sign() + amount(l.netAmount()));
            for (String w : wrapped) {
                text(cs, regular, 9.5f, MARGIN, y, w);
                y -= rowHeight;
            }
            y += rowHeight - rowStep;
        }

        private void totals() throws IOException {
            // MVA spesifisert per sats, med grunnlag (bokføringsforskriften § 5-1-1 nr. 6)
            Map<String, BigDecimal[]> byCode = new LinkedHashMap<>();
            for (IssuedInvoice.Line l : inv.lines()) {
                BigDecimal[] sums = byCode.computeIfAbsent(l.vatCode(), k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
                sums[0] = sums[0].add(l.netAmount());
                sums[1] = sums[1].add(l.vatAmount());
            }
            float needed = 70 + (vat ? byCode.size() * 13 : 0);
            if (y - needed < 120 + bottomOffset) {
                newPage();
            }
            // Streken under siste varelinje
            rule(cs, MARGIN, RIGHT, y + ruleAbove - 1, 0.55f);
            y -= 6;
            float left = y;
            if (vat) {
                text(cs, bold, 8.5f, MARGIN, left, "MVA-sats");
                textRight(cs, bold, 8.5f, 215, left, "Grunnlag");
                textRight(cs, bold, 8.5f, 280, left, "MVA");
                left -= 13;
                for (var e : byCode.entrySet()) {
                    VatCode code = VatCode.fromCode(e.getKey()).orElseThrow();
                    String label = code.ratePercent().signum() > 0 ? "MVA " + code.label()
                        : code == VatCode.EXEMPT ? "Unntatt MVA" : "Fritatt MVA (0 %)";
                    text(cs, regular, 9, MARGIN, left, label);
                    textRight(cs, regular, 9, 215, left, signed(e.getValue()[0]));
                    textRight(cs, regular, 9, 280, left, signed(e.getValue()[1]));
                    left -= 13;
                }
            } else {
                text(cs, regular, 8.5f, MARGIN, left, "Selger er ikke registrert i Merverdiavgiftsregisteret.");
                left -= 13;
            }
            float r = y;
            text(cs, regular, 9.5f, C_RIGHT, r, "Nettobeløp");
            textRight(cs, regular, 9.5f, RIGHT, r, sign() + amount(inv.subtotal()));
            r -= 13;
            if (vat) {
                text(cs, regular, 9.5f, C_RIGHT, r, "Merverdiavgift");
                textRight(cs, regular, 9.5f, RIGHT, r, sign() + amount(inv.vatTotal()));
                r -= 13;
            }
            cs.setStrokingColor(accent == java.awt.Color.BLACK ? new java.awt.Color(140, 140, 140) : accent);
            cs.setLineWidth(1f);
            cs.moveTo(C_RIGHT, r + 3);
            cs.lineTo(RIGHT, r + 3);
            cs.stroke();
            r -= 16;
            text(cs, bold, 12, C_RIGHT, r, credit ? "TIL GODE" : "Å BETALE");
            textRight(cs, bold, 12, RIGHT, r, sign() + "kr " + amount(inv.total()));
            y = Math.min(left, r) - 16;
        }

        /** Betalingsinformasjon nederst på siste side, som på vanlige norske fakturaer */
        private void payment() throws IOException {
            float top = PAYMENT_TOP + bottomOffset;
            if (y < top + 12) {
                newPage();
            }
            float py = top;
            PDFont italic = italic();
            if (!credit) {
                text(cs, italic, 7.5f, MARGIN, py, "Ved betaling etter forfall kan det påløpe forsinkelsesrente etter forsinkelsesrenteloven og purregebyr.");
                py -= 10;
                text(cs, italic, 7.5f, MARGIN, py, "Ved innsigelse vil kravet kunne bli sendt til forliksrådet, jf. tvisteloven § 5-2.");
            }
            py -= 26;
            String heading = credit ? "KREDITNOTA" : "BETALINGSINFORMASJON";
            text(cs, bold, 12, MARGIN, py, heading);
            float bandX = MARGIN + bold.getStringWidth(heading) / 1000 * 12 + 14;
            cs.setNonStrokingColor(accent == java.awt.Color.BLACK ? new java.awt.Color(255, 249, 196) : mix(accent, 0.18f));
            cs.addRect(bandX, py - 2, RIGHT - bandX, 12);
            cs.fill();
            cs.setNonStrokingColor(0f);
            py -= 24;
            float col2 = MARGIN + 210;
            if (credit) {
                for (String l : wrap("Beløpet trekkes fra faktura " + inv.creditsNumber()
                        + ", eller betales tilbake dersom fakturaen er betalt.", regular, 10, RIGHT - MARGIN)) {
                    text(cs, regular, 10, MARGIN, py, l);
                    py -= 14;
                }
                return;
            }
            float left = py;
            payRow(MARGIN, left, "Fakturanummer:", inv.number());
            left -= 14;
            payRow(MARGIN, left, "Beløp:", "kr " + amount(inv.total()));
            left -= 14;
            if (inv.seller().swift() != null) {
                payRow(MARGIN, left, "SWIFT:", inv.seller().swift());
            }
            float r = py;
            text(cs, bold, 10, col2, r, "Husk å merke betalingen med fakturanummer!");
            r -= 14;
            payRow(col2, r, "Bankkonto:", InvoiceSettings.formatAccount(inv.seller().bankAccount()));
            r -= 14;
            String iban = InvoiceSettings.iban(inv.seller().bankAccount());
            if (iban != null) {
                payRow(col2, r, "IBAN:", iban);
            }
            payRow(col2, r - 14, "Forfallsdato:", date(inv.dueDate()));
        }

        private void payRow(float x, float at, String label, String value) throws IOException {
            text(cs, regular, 10, x, at, label);
            text(cs, regular, 10, x + 95, at, value);
        }

        /**
         * Bunnlinjen på hver side: navn, Foretaksregisteret og org.nr. med «MVA» når selger er registrert
         * (foretaksregisterloven § 10-2, merverdiavgiftsloven), telefon og e-post.
         */
        private void footer(PDPageContentStream s) throws IOException {
            IssuedInvoice.Seller seller = inv.seller();
            float at = 34 + bottomOffset;
            rule(s, MARGIN, RIGHT, at + 14, 0.55f);
            List<String> parts = new ArrayList<>();
            parts.add((seller.businessRegistered() ? "FORETAKSREGISTERET " : "ORG.NR. ") + seller.orgNumber() + (vat ? " MVA" : ""));
            if (seller.phone() != null) {
                parts.add("TELEFON: " + seller.phone());
            }
            if (seller.email() != null) {
                parts.add("E-POST: " + seller.email());
            }
            String name = seller.name().toUpperCase(Locale.ROOT);
            float size = 7.5f;
            float x = MARGIN;
            text(s, bold, size, x, at, name);
            x += bold.getStringWidth(safe(bold, name)) / 1000 * size;
            for (String p : parts) {
                String piece = " // " + p;
                float w = regular.getStringWidth(safe(regular, piece)) / 1000 * size;
                if (x + w > RIGHT) {
                    at -= 10;
                    x = MARGIN;
                    piece = p;
                    w = regular.getStringWidth(safe(regular, piece)) / 1000 * size;
                }
                s.setNonStrokingColor(0.35f);
                text(s, regular, size, x, at, piece);
                s.setNonStrokingColor(0f);
                x += w;
            }
        }

        private PDFont italic() {
            return new PDType1Font(switch (layout.font()) {
                case SANS -> Standard14Fonts.FontName.HELVETICA_OBLIQUE;
                case SERIF -> Standard14Fonts.FontName.TIMES_ITALIC;
                case MONO -> Standard14Fonts.FontName.COURIER_OBLIQUE;
            });
        }

        private String sign() {
            return credit ? "-" : "";
        }

        /** Med minus på kreditnota, men aldri «-0,00» */
        private String signed(BigDecimal value) {
            return (value.signum() == 0 ? "" : sign()) + amount(value);
        }
    }

    private static String date(LocalDate date) {
        return date == null ? "" : DATE.format(date);
    }

    private static void text(PDPageContentStream cs, PDFont font, float size, float x, float y, String text) throws IOException {
        cs.beginText();
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y);
        cs.showText(safe(font, text));
        cs.endText();
    }

    private static void textRight(PDPageContentStream cs, PDFont font, float size, float right, float y, String text)
            throws IOException {
        String safe = safe(font, text);
        text(cs, font, size, right - font.getStringWidth(safe) / 1000 * size, y, safe);
    }

    /** Standardfontene kan bare WinAnsi (æøå går fint); andre tegn byttes ut så PDF-en alltid lages. */
    static String safe(PDFont font, String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        text.replace(' ', ' ').replace(' ', ' ').replace('−', '-').replace('\t', ' ')
            .replace('\n', ' ').replace('\r', ' ')
            .codePoints().forEach(cp -> {
                String ch = new String(Character.toChars(cp));
                try {
                    font.encode(ch);
                    out.append(ch);
                } catch (IOException | IllegalArgumentException e) {
                    out.append('?');
                }
            });
        return out.toString();
    }

    private static List<String> wrap(String text, PDFont font, float size, float width) throws IOException {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : safe(font, text).split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (font.getStringWidth(candidate) / 1000 * size > width && !line.isEmpty()) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(candidate);
            }
        }
        lines.add(line.toString());
        return lines;
    }
}
