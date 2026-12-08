package no.aeregnskap.documents;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.LayerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * Kjøres som en egen prosess av {@link IsolatedPdf}. Leser source.pdf i arbeidsmappen og skriver result.txt:
 * antall sider, om den er kryptert, og deretter teksten. Feiler noe, avsluttes prosessen uten resultat.
 */
public final class PdfWorker {

    private PdfWorker() {
    }

    public static void main(String[] args) throws IOException {
        IsolatedPdf.Mode mode = IsolatedPdf.Mode.valueOf(args[0]);
        int maxPages = Integer.parseInt(args[1]);
        int maxText = Integer.parseInt(args[2]);
        try (PDDocument pdf = Loader.loadPDF(Path.of("source.pdf").toFile());
             Writer out = Files.newBufferedWriter(Path.of("result.txt"), StandardCharsets.UTF_8)) {
            int pages = pdf.getNumberOfPages();
            out.write(pages + " " + pdf.isEncrypted() + "\n");
            if (pdf.isEncrypted()) {
                return;
            }
            switch (mode) {
                case PAGES -> { }
                case LAYOUT -> {
                    var layout = new Layout(new Limited(out, maxText));
                    layout.setSortByPosition(true);
                    layout.setEndPage(Math.min(maxPages, pages));
                    layout.writeText(pdf, Writer.nullWriter());
                }
                case IMPORT -> {
                    try (var target = new PDDocument()) {
                        new LayerUtility(target).importPageAsForm(pdf, 0);
                    }
                }
            }
        }
    }

    /** Samler bokstavene på en linje til biter. Et stort mellomrom, som mellom to kolonner, gir en ny bit. */
    private static final class Layout extends PDFTextStripper {

        private final Writer out;
        private final StringBuilder text = new StringBuilder();
        private int line;
        private float from;
        private float to;
        private float y;
        private float height;
        private boolean space;

        Layout(Writer out) {
            this.out = out;
        }

        @Override
        protected void writeString(String word, List<TextPosition> positions) throws IOException {
            for (TextPosition p : positions) {
                String c = p.getUnicode();
                if (c == null || c.isBlank()) {
                    space = true;
                    continue;
                }
                float width = p.getWidthOfSpace() > 0 ? p.getWidthOfSpace() : p.getFontSizeInPt() / 4;
                float gap = p.getXDirAdj() - to;
                if (text.length() > 0 && gap > 2.5f * width) {
                    cell();
                }
                if (text.length() == 0) {
                    from = p.getXDirAdj();
                    y = p.getYDirAdj();
                    height = Math.max(p.getHeightDir(), p.getFontSizeInPt());
                } else if (space) {
                    text.append(' ');
                }
                text.append(c);
                to = p.getXDirAdj() + p.getWidthDirAdj();
                space = false;
            }
        }

        @Override
        protected void writeWordSeparator() {
            space = true;
        }

        @Override
        protected void writeLineSeparator() throws IOException {
            cell();
            line++;
        }

        @Override
        protected void writePageEnd() throws IOException {
            cell();
            line++;
        }

        private void cell() throws IOException {
            if (text.length() > 0) {
                String clean = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("[\\p{Cntrl}\\p{Cs}\\p{Co}\\s]+", " ").strip();
                if (!clean.isEmpty()) {
                    out.write(getCurrentPageNo() + "\t" + line + "\t" + Math.round(y) + "\t" + Math.round(height) + "\t"
                        + Math.round(from) + "\t" + Math.round(to) + "\t" + clean + "\n");
                }
            }
            text.setLength(0);
            space = false;
        }
    }

    private static final class Limited extends Writer {

        private final Writer out;
        private int left;

        Limited(Writer out, int max) {
            this.out = out;
            this.left = max;
        }

        @Override
        public void write(char[] chars, int start, int length) throws IOException {
            left -= length;
            if (left < 0) {
                throw new IOException("PDF-teksten er for stor");
            }
            out.write(chars, start, length);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }
}
