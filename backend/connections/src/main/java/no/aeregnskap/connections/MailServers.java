package no.aeregnskap.connections;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;

import no.aeregnskap.platform.web.ApiProblem;

/** Kjente e-postleverandører med faste servere, og kontroll av egne servere for «Annen». */
final class MailServers {

    enum Provider { ONE_COM, GMAIL, ZOHO_EU, OTHER }

    /** Serverne for en tilkobling. TLS: IMAP 993 og SMTP 465 er kryptert fra start, SMTP 587 bruker STARTTLS. */
    record Servers(String imapHost, int imapPort, String smtpHost, int smtpPort, boolean tls) {
    }

    private MailServers() {
    }

    /** Faste servere for kjente leverandører; {@code null} for OTHER */
    static Servers known(Provider provider, String email) {
        String domain = email.substring(email.indexOf('@') + 1).toLowerCase(Locale.ROOT);
        return switch (provider) {
            case ONE_COM -> new Servers("imap.one.com", 993, "send.one.com", 465, true);
            case GMAIL -> new Servers("imap.gmail.com", 993, "smtp.gmail.com", 465, true);
            // Zoho: egne domener (organisasjon) bruker «pro»-serverne, @zoho.eu-adresser de vanlige
            case ZOHO_EU -> domain.equals("zoho.eu") || domain.equals("zohomail.eu")
                ? new Servers("imap.zoho.eu", 993, "smtp.zoho.eu", 465, true)
                : new Servers("imappro.zoho.eu", 993, "smtppro.zoho.eu", 465, true);
            case OTHER -> null;
        };
    }

    /**
     * Egne servere må være offentlige adresser med vanlige, krypterte porter. Hindrer at serveren vår
     * brukes til å nå interne tjenester. {@code allowPrivate} er bare for lokale tester.
     */
    static Servers checkOther(String imapHost, Integer imapPort, String smtpHost, Integer smtpPort, boolean allowPrivate,
                              Boolean tls) {
        String imap = host(imapHost, "INVALID_IMAP_HOST", "Skriv inn IMAP-serveren, for eksempel imap.firma.no.");
        String smtp = host(smtpHost, "INVALID_SMTP_HOST", "Skriv inn SMTP-serveren, for eksempel smtp.firma.no.");
        int ip = imapPort == null ? 993 : imapPort;
        int sp = smtpPort == null ? 465 : smtpPort;
        boolean secure = tls == null || tls;
        if (!allowPrivate) {
            if (ip != 993) {
                throw ApiProblem.invalid("INVALID_IMAP_PORT", "IMAP må bruke port 993 (kryptert).");
            }
            if (sp != 465 && sp != 587) {
                throw ApiProblem.invalid("INVALID_SMTP_PORT", "SMTP må bruke port 465 eller 587 (kryptert).");
            }
            if (!secure) {
                throw ApiProblem.invalid("TLS_REQUIRED", "Tilkoblingen må være kryptert.");
            }
            requirePublic(imap);
            requirePublic(smtp);
        } else if (ip < 1 || ip > 65535 || sp < 1 || sp > 65535) {
            throw ApiProblem.invalid("INVALID_PORT", "Ugyldig port.");
        }
        return new Servers(imap, ip, smtp, sp, secure);
    }

    private static String host(String raw, String code, String message) {
        String h = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (!h.matches("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+") || h.length() > 253) {
            throw ApiProblem.invalid(code, message);
        }
        return h;
    }

    static void requirePublic(String host) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw ApiProblem.invalid("UNKNOWN_HOST", "Fant ikke serveren " + host + ".");
        }
        for (InetAddress a : addresses) {
            byte[] b = a.getAddress();
            boolean cgnat = b.length == 4 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64;
            boolean ula = b.length == 16 && (b[0] & 0xFE) == 0xFC;
            if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress() || cgnat || ula) {
                throw ApiProblem.invalid("PRIVATE_HOST", "Serveren " + host + " er ikke en offentlig e-postserver.");
            }
        }
    }
}
