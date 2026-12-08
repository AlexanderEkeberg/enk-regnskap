package no.aeregnskap.documents;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.web.ApiProblem;

/**
 * Lagrer og henter filer for innlogget foretak. Kalles med foretaket satt (RLS), inne i en transaksjon.
 *
 * <p>Typen bestemmes av innholdet (de første bytene), aldri av filnavnet eller nettleseren. Logoer tegnes om til
 * en liten PNG ved opplasting: det fjerner metadata, beviser at det er et bilde, og holder PDF-ene små.
 */
@Component
public class Documents {

    public enum Purpose { LOGO, LETTERHEAD, VOUCHER }

    public record StoredDocument(UUID id, Purpose purpose, String filename, String contentType, byte[] content) {
    }

    private static final java.util.regex.Pattern XML_INVOICE = java.util.regex.Pattern.compile(
        "<(?:[A-Za-z_][A-Za-z0-9_.-]{0,30}:)?(?:Invoice|CreditNote)(?=[\\s/>])");
    static final int MAX_BYTES = 10 * 1024 * 1024;
    static final int MAX_LOGO_UPLOAD = 2 * 1024 * 1024;
    /** Større bilder avvises før de pakkes ut, så et lite «bildebombe»-bilde ikke fyller minnet */
    static final int MAX_LOGO_PIXELS_SIDE = 4000;
    /** Logoen lagres høyst så stor; på fakturaen er den rundt 4 cm bred */
    static final int LOGO_BOX_WIDTH = 800;
    static final int LOGO_BOX_HEIGHT = 400;

    private final JdbcClient jdbc;
    private final AuditLog audit;

    Documents(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID store(Purpose purpose, String filename, byte[] content) {
        if (content == null || content.length == 0) {
            throw ApiProblem.invalid("FILE_EMPTY", "Filen er tom.");
        }
        String name = cleanName(filename);
        String type = detect(content);
        byte[] data = content;
        switch (purpose) {
            case LOGO -> {
                if (content.length > MAX_LOGO_UPLOAD) {
                    throw ApiProblem.invalid("FILE_TOO_LARGE", "Logoen kan være maks 2 MB.");
                }
                if (!"image/png".equals(type) && !"image/jpeg".equals(type)) {
                    throw ApiProblem.invalid("FILE_TYPE", "Logoen må være PNG eller JPEG.");
                }
                data = normalizeLogo(content);
                type = "image/png";
                name = name.replaceAll("\\.[A-Za-z0-9]{1,5}$", "") + ".png";
            }
            case LETTERHEAD -> {
                checkSize(content);
                if (!"application/pdf".equals(type)) {
                    throw ApiProblem.invalid("FILE_TYPE", "Brevarket må være en PDF.");
                }
            }
            case VOUCHER -> {
                checkSize(content);
                if (type == null) {
                    throw ApiProblem.invalid("FILE_TYPE", "Bilaget må være PDF, PNG, JPEG eller EHF (XML).");
                }
            }
        }
        UUID id = jdbc.sql("""
            INSERT INTO documents (company_id, purpose, filename, content_type, size_bytes, sha256, content, uploaded_by)
            VALUES (current_company_id(), ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
            .params(purpose.name(), name, type, data.length, sha256(data), data, actor())
            .query(UUID.class).single();
        UUID companyId = jdbc.sql("SELECT current_company_id()").query(UUID.class).single();
        audit.record(AuditEvent.of("DOCUMENT_STORED").company(companyId).actor(actor())
            .detail("documentId", id.toString()).detail("purpose", purpose.name()).detail("bytes", String.valueOf(data.length)));
        return id;
    }

    /** Filen hvis den finnes for innlogget foretak (RLS skjuler andres) */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<StoredDocument> load(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT id, purpose, filename, content_type, content FROM documents WHERE id = ?").param(id)
            .query((rs, n) -> new StoredDocument(rs.getObject("id", UUID.class), Purpose.valueOf(rs.getString("purpose")),
                rs.getString("filename"), rs.getString("content_type"), rs.getBytes("content"))).optional();
    }

    private static void checkSize(byte[] content) {
        if (content.length > MAX_BYTES) {
            throw ApiProblem.invalid("FILE_TOO_LARGE", "Filen kan være maks 10 MB.");
        }
    }

    /** Filtypen ut fra innholdet, før filen er lagret; {@code null} når den ikke kan lagres som bilag */
    public static String contentType(byte[] content) {
        return content == null ? null : detect(content);
    }

    /** PDF, PNG, JPEG eller XML ut fra de første bytene; ellers {@code null} */
    static String detect(byte[] b) {
        if (starts(b, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
            return "application/pdf";
        }
        if (starts(b, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return "image/png";
        }
        if (starts(b, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        int i = 0;
        if (starts(b, 0xEF, 0xBB, 0xBF)) {
            i = 3;
        }
        while (i < b.length && i < 64 && Character.isWhitespace(b[i])) {
            i++;
        }
        String head = new String(b, i, Math.min(b.length - i, 128), StandardCharsets.US_ASCII);
        return head.startsWith("<?xml") || XML_INVOICE.matcher(head).lookingAt() ? "application/xml" : null;
    }

    private static boolean starts(byte[] b, int... prefix) {
        if (b.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((b[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** Leser størrelsen fra filhodet først, pakker ut, skalerer ned og lagrer som PNG med gjennomsiktighet */
    static byte[] normalizeLogo(byte[] content) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
            var readers = ImageIO.getImageReaders(in);
            if (in == null || !readers.hasNext()) {
                throw unreadable();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w < 16 || h < 16 || w > MAX_LOGO_PIXELS_SIDE || h > MAX_LOGO_PIXELS_SIDE) {
                    throw ApiProblem.invalid("LOGO_SIZE", "Logoen må være mellom 16 og 4000 piksler på hver side.");
                }
                BufferedImage src = reader.read(0);
                double scale = Math.min(1.0, Math.min((double) LOGO_BOX_WIDTH / w, (double) LOGO_BOX_HEIGHT / h));
                int tw = Math.max(1, (int) Math.round(w * scale));
                int th = Math.max(1, (int) Math.round(h * scale));
                BufferedImage out = new BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = out.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    g.drawImage(src, 0, 0, tw, th, null);
                } finally {
                    g.dispose();
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ImageIO.write(out, "png", bytes);
                return bytes.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiProblem p) {
                throw p;
            }
            throw unreadable();
        }
    }

    private static ApiProblem unreadable() {
        return ApiProblem.invalid("LOGO_UNREADABLE", "Kunne ikke lese bildet. Lagre logoen som PNG og prøv igjen.");
    }

    private static String cleanName(String filename) {
        String n = filename == null ? "" : filename.replaceAll("[\\\\/]", "_").replaceAll("[\\p{Cntrl}\"]", "").strip();
        if (n.isEmpty()) {
            n = "fil";
        }
        return n.length() > 200 ? n.substring(n.length() - 200) : n;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static UUID actor() {
        return CurrentUsers.current().map(u -> u.id()).orElse(null);
    }
}
