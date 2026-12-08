package no.aeregnskap.invoicing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import no.aeregnskap.platform.web.ApiProblem;

/** Visuelle innstillinger som kopieres til fakturaen ved utstedelse. Marger er i millimeter. */
public record InvoiceLayout(Template template, Font font, boolean logoRight, int top, int bottom, int left, int right) {

    public enum Template { CLASSIC, MODERN, COMPACT, LETTERHEAD }
    public enum Font { SANS, SERIF, MONO }

    static final InvoiceLayout DEFAULT = new InvoiceLayout(Template.CLASSIC, Font.SANS, false, 48, 24, 17, 17);

    void validate() {
        if (template == null || font == null || top < 12 || top > 60 || bottom < 12 || bottom > 45
            || left < 12 || left > 35 || right < 12 || right > 35) {
            throw ApiProblem.invalid("INVALID_INVOICE_LAYOUT",
                "Velg mal og skrift. Toppmargen kan være 12–60 mm, bunn 12–45 mm og sidene 12–35 mm.");
        }
    }

    static InvoiceLayout read(ResultSet row, String prefix) throws SQLException {
        return new InvoiceLayout(Template.valueOf(row.getString(prefix + "pdf_template")),
            Font.valueOf(row.getString(prefix + "pdf_font")), row.getBoolean(prefix + "logo_right"),
            row.getInt(prefix + "margin_top"), row.getInt(prefix + "margin_bottom"),
            row.getInt(prefix + "margin_left"), row.getInt(prefix + "margin_right"));
    }

    List<Object> columns() {
        return List.of(template.name(), font.name(), logoRight, top, bottom, left, right);
    }
}
