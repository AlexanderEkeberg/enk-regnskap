package no.aeregnskap.purchases;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Hva et vedlegg er. Bare {@code OTHER} legges i «Andre vedlegg», og det krever at ingenting tyder på en betaling:
 * er vi i tvil, skal brukeren se det ({@code UNSURE}), så en faktura ikke blir borte.
 */
enum VoucherKind {
    INVOICE, RECEIPT, CREDIT_NOTE, REMINDER, UNSURE, OTHER;

    private static final int SMALL_IMAGE = 25 * 1024;
    private static final Pattern OTHER_NAME = Pattern.compile("(?iu)datablad|data[ _-]?sheet|vilk[åa]r|betingelser|angrerett|withdrawal"
        + "|brukerveiledning|bruksanvisning|brosjyre|katalog|nyhetsbrev|newsletter|ordrebekreftelse|pakkseddel"
        + "|(?<!\\p{L})(?:spec|specification|terms|conditions|manual|logo|signatur|signature|banner|tilbud)(?!\\p{L})");
    private static final Pattern INVOICE_NAME = Pattern.compile("(?iu)faktura|invoice|kvittering|receipt|rechnung|kreditnota|credit[ _-]?note|purring");
    private static final Pattern INVOICE_TITLE = Pattern.compile("(?iu)(?:salgs|mva-)?faktura\\b|(?:tax |vat |sales )?invoice\\b|rechnung\\b");
    private static final Pattern RECEIPT_TITLE = Pattern.compile("(?iu)(?:salgs|betalings|kjøps|ordre)?kvittering\\b|(?:payment |sales )?receipt\\b");
    private static final Pattern CREDIT_TITLE = Pattern.compile("(?iu)kredit(?:nota|faktura)\\b|credit (?:note|memo)\\b|gutschrift\\b");
    private static final Pattern REMINDER_TITLE = Pattern.compile("(?iu)(?:\\d\\.? ?(?:gangs )?)?(?:purring|betalingspåminnelse|betalingsoppfordring"
        + "|inkassovarsel|inkassokrav|payment reminder|reminder)\\b");
    private static final Pattern OTHER_TITLE = Pattern.compile("(?iu)(?:(?:generelle|alminnelige|våre|salgs-? ?og leverings)[ -]?)?(?:vilkår|betingelser)\\b"
        + "|tilbud\\b|ordrebekreftelse\\b|order confirmation\\b|(?:produkt|teknisk )?datablad\\b|data ?sheet\\b|pakkseddel\\b|følgeseddel\\b|prisliste\\b"
        + "|nyhetsbrev\\b|newsletter\\b|personvernerklæring\\b|privacy policy\\b|terms (?:of|and|&)\\b|angrerettskjema\\b|angreskjema\\b|bruksanvisning\\b");

    /** Uten lesbar tekst har vi bare filnavnet og størrelsen */
    static VoucherKind fromFile(String filename, String contentType, int size) {
        String name = filename == null ? "" : filename;
        boolean invoice = INVOICE_NAME.matcher(name).find();
        if (!invoice && OTHER_NAME.matcher(name).find()) return OTHER;
        // Små bilder i e-post er nesten alltid logoer og ikoner
        return !invoice && contentType.startsWith("image/") && size < SMALL_IMAGE ? OTHER : UNSURE;
    }

    static VoucherKind fromText(String filename, PageText page, VoucherSuggestion read) {
        String name = filename == null ? "" : filename;
        var headings = page.headings();
        if (has(headings, CREDIT_TITLE)) return CREDIT_NOTE;
        if (has(headings, REMINDER_TITLE)) return REMINDER;
        boolean invoice = has(headings, INVOICE_TITLE);
        boolean receipt = has(headings, RECEIPT_TITLE);
        boolean title = invoice || receipt;
        boolean other = has(headings, OTHER_TITLE) || (OTHER_NAME.matcher(name).find() && !INVOICE_NAME.matcher(name).find());
        boolean amount = page.lines().stream().limit(2_000).anyMatch(l -> !VatBreakdown.amounts(l.substring(0, Math.min(l.length(), 500))).isEmpty());
        var fields = read.fields();
        int points = (title ? 2 : 0) + (INVOICE_NAME.matcher(name).find() ? 1 : 0) + (found(fields, "invoiceNumber") ? 2 : 0)
            + (found(fields, "kid") ? 2 : 0) + (found(fields, "grossTotal") ? 2 : 0) + (found(fields, "dueDate") ? 1 : 0)
            + (found(fields, "bankAccount") ? 1 : 0) + (found(fields, "supplierOrg") ? 1 : 0) + (read.lines().isEmpty() ? 0 : 1)
            - (other ? 3 : 0) - (amount ? 0 : 3);
        if (other) return points >= 1 ? UNSURE : OTHER;
        if (points >= 4) return receipt && !invoice && !found(fields, "dueDate") ? RECEIPT : INVOICE;
        return amount || title || points >= 1 ? UNSURE : OTHER;
    }

    private static boolean has(Iterable<String> headings, Pattern title) {
        for (String h : headings) {
            if (title.matcher(h).lookingAt()) return true;
        }
        return false;
    }

    /** Også et felt vi så, men ikke kunne lese entydig, er et tegn på en faktura */
    private static boolean found(Map<String, VoucherSuggestion.Field> fields, String key) {
        var field = fields.get(key);
        return field != null && !"MISSING".equals(field.confidence());
    }
}
