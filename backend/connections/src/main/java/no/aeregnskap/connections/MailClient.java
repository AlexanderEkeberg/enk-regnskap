package no.aeregnskap.connections;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.function.Function;

import javax.net.ssl.SSLException;

import jakarta.activation.DataHandler;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.StoreClosedException;
import jakarta.mail.Transport;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import jakarta.mail.util.ByteArrayDataSource;

/**
 * IMAP og SMTP mot foretakets egen e-post. Innboksen åpnes bare for lesing; ingenting merkes, flyttes eller slettes.
 * Passordet holdes bare i minnet mens tilkoblingen brukes og skrives aldri til logg.
 */
class MailClient {

    /** Største vedlegg som hentes (samme grense som bilag) */
    static final int MAX_ATTACHMENT = 10 * 1024 * 1024;
    /** Samlet grense per e-post, så én e-post med mange store vedlegg ikke fyller minnet. Resten hoppes over. */
    static final int MAX_ATTACHMENTS = 30;
    static final long MAX_MESSAGE = 40L * 1024 * 1024;
    /** Flest e-poster som behandles per kjøring, så minnet og tiden holdes nede */
    static final int MAX_MESSAGES = 50;
    /** Første gang: e-poster mottatt de siste 30 dagene */
    static final int FIRST_RUN_DAYS = 30;

    record Account(String email, String username, String password, MailServers.Servers servers) {
    }

    record Attachment(String filename, byte[] content) {
    }

    record Incoming(long uid, String key, String from, List<Attachment> attachments) {
    }

    /**
     * @param lastUid siste e-post som er ferdig behandlet. Neste henting fortsetter etter den.
     * @param unreadable e-poster som ikke lot seg lese og ble hoppet over
     * @param more om det ligger flere igjen til neste henting
     * @param failedUid e-posten som forbindelsen falt ut på, når {@code problem} er satt
     * @param problem satt når forbindelsen falt ut underveis; det som alt er behandlet, gjelder
     */
    record FetchResult(long uidValidity, long lastUid, int unreadable, boolean more, Long failedUid, MailProblem problem) {
    }

    /** Avgjør hva som skjer videre etter en e-post */
    enum Next { CONTINUE, UNREADABLE, STOP }

    private static final int TIMEOUT_MS = 20_000;
    /** Lengste tid på én henting. Resten tas neste gang, så «Hent nå» svarer og andre foretak slipper til. */
    private static final Duration MAX_TIME = Duration.ofSeconds(90);

    /** Logger inn på IMAP (og SMTP når {@code smtp}). Kaster {@link MailProblem} med norsk melding. */
    void verify(Account account, boolean smtp) {
        try (Store store = imap(account)) {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            inbox.close(false);
        } catch (MessagingException e) {
            throw MailProblem.from(e, "IMAP");
        }
        if (smtp) {
            Session session = smtpSession(account);
            try (Transport t = session.getTransport()) {
                t.connect(account.servers().smtpHost(), account.servers().smtpPort(), account.username(), account.password());
            } catch (MessagingException e) {
                throw MailProblem.from(e, "SMTP");
            }
        }
    }

    /**
     * Går gjennom nye e-poster i innboksen etter {@code lastUid}. Hver e-post med vedlegg sendes til {@code handler}
     * én om gangen, så bare én e-post ligger i minnet av gangen. En e-post som ikke kan leses, hoppes over; den skal ikke
     * stoppe de som kommer etter.
     */
    FetchResult fetch(Account account, Long uidValidity, Long lastUid, Function<Incoming, Next> handler) {
        long deadline = System.nanoTime() + MAX_TIME.toNanos();
        try (Store store = imap(account)) {
            Folder folder = store.getFolder("INBOX");
            folder.open(Folder.READ_ONLY);
            try {
                UIDFolder uids = (UIDFolder) folder;
                long validity = uids.getUIDValidity();
                boolean continuing = lastUid != null && uidValidity != null && uidValidity == validity;
                Message[] messages = continuing
                    ? uids.getMessagesByUID(lastUid + 1, UIDFolder.MAXUID)
                    : folder.search(new ReceivedDateTerm(ComparisonTerm.GE,
                        Date.from(Instant.now().minus(FIRST_RUN_DAYS, ChronoUnit.DAYS))));
                List<Message> list = new ArrayList<>(Arrays.asList(messages));
                list.removeIf(m -> m == null);
                list.sort(Comparator.comparingLong(m -> uid(uids, m)));
                long max = continuing ? lastUid : 0;
                int seen = 0;
                int unreadable = 0;
                for (Message m : list) {
                    long uid = uid(uids, m);
                    if (continuing && uid <= lastUid) {
                        continue; // noen servere gir alltid siste e-post
                    }
                    if (seen >= MAX_MESSAGES || System.nanoTime() > deadline) {
                        return new FetchResult(validity, max, unreadable, true, null, null);
                    }
                    seen++;
                    Next next = Next.CONTINUE;
                    try {
                        List<Attachment> attachments = new ArrayList<>();
                        collect(m, attachments, 0);
                        if (!attachments.isEmpty()) {
                            String id = m instanceof MimeMessage mm ? clean(mm.getMessageID()) : null;
                            String key = id != null && !id.isBlank() && id.length() <= 400 ? id : validity + ":" + uid;
                            next = handler.apply(new Incoming(uid, key, sender(m), attachments));
                        }
                    } catch (MessagingException | IOException | IllegalArgumentException | ClassCastException e) {
                        if (!folder.isOpen() || !store.isConnected() || lostConnection(e)) {
                            return new FetchResult(validity, max, unreadable, true, uid, MailProblem.from(e, "IMAP"));
                        }
                        next = Next.UNREADABLE;
                    }
                    if (next == Next.STOP) {
                        return new FetchResult(validity, max, unreadable, true, null, null);
                    }
                    if (next == Next.UNREADABLE) {
                        unreadable++;
                    }
                    max = Math.max(max, uid);
                }
                return new FetchResult(validity, max, unreadable, false, null, null);
            } finally {
                if (folder.isOpen()) {
                    folder.close(false);
                }
            }
        } catch (MessagingException e) {
            throw MailProblem.from(e, "IMAP");
        }
    }

    private static boolean lostConnection(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof FolderClosedException || cause instanceof StoreClosedException
                || cause instanceof SocketException || cause instanceof SocketTimeoutException || cause instanceof SSLException) {
                return true;
            }
        }
        return false;
    }

    /** Uten kontrolltegn, som databasen ikke tar imot og som ikke hører hjemme i en adresse */
    private static String clean(String value) {
        return value == null ? null : value.replaceAll("\\p{Cntrl}", "").strip();
    }

    /** Sender e-post med vedlegg fra foretakets egen adresse */
    void send(Account account, String to, String subject, String text, Attachment attachment, String contentType) {
        Session session = smtpSession(account);
        try {
            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(account.email()));
            message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to, true));
            message.setSubject(subject, "UTF-8");
            MimeBodyPart body = new MimeBodyPart();
            body.setText(text, "UTF-8");
            MimeBodyPart file = new MimeBodyPart();
            file.setDataHandler(new DataHandler(new ByteArrayDataSource(attachment.content(), contentType)));
            file.setFileName(attachment.filename());
            file.setDisposition(Part.ATTACHMENT);
            message.setContent(new MimeMultipart(body, file));
            message.setSentDate(new Date());
            try (Transport t = session.getTransport()) {
                t.connect(account.servers().smtpHost(), account.servers().smtpPort(), account.username(), account.password());
                t.sendMessage(message, message.getAllRecipients());
            }
        } catch (MessagingException e) {
            throw MailProblem.from(e, "SMTP");
        }
    }

    private static long uid(UIDFolder folder, Message m) {
        try {
            return folder.getUID(m);
        } catch (MessagingException e) {
            return -1;
        }
    }

    private static String sender(Message m) throws MessagingException {
        var from = m.getFrom();
        if (from != null && from.length > 0 && from[0] instanceof InternetAddress a && a.getAddress() != null) {
            return clean(a.getAddress()).toLowerCase(Locale.ROOT);
        }
        return null;
    }

    /** Finner vedlegg: PDF og EHF (XML) uansett, bilder bare når de er lagt ved (ikke logoer i signaturen) */
    private static void collect(Part part, List<Attachment> out, int depth) throws MessagingException, IOException {
        if (depth > 10) {
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) part.getContent();
            for (int i = 0; i < mp.getCount(); i++) {
                collect(mp.getBodyPart(i), out, depth + 1);
            }
            return;
        }
        if (part.isMimeType("message/rfc822")) {
            Object inner = part.getContent();
            if (inner instanceof Part p) {
                collect(p, out, depth + 1);
            }
            return;
        }
        String name = part.getFileName();
        if (name == null) {
            return;
        }
        try {
            name = MimeUtility.decodeText(name);
        } catch (java.io.UnsupportedEncodingException ignored) {
            // behold navnet slik det står
        }
        String lower = name.toLowerCase(Locale.ROOT);
        boolean document = lower.endsWith(".pdf") || lower.endsWith(".xml") || part.isMimeType("application/pdf");
        boolean image = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
        boolean attached = Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition());
        if (!document && !(image && attached)) {
            return;
        }
        long total = out.stream().mapToLong(a -> a.content().length).sum();
        if (out.size() >= MAX_ATTACHMENTS || total >= MAX_MESSAGE) {
            return;
        }
        byte[] bytes = read(part.getInputStream());
        if (bytes != null && bytes.length > 0) {
            out.add(new Attachment(name, bytes));
        }
    }

    /** Leser høyst {@link #MAX_ATTACHMENT} byte; større vedlegg hoppes over */
    private static byte[] read(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() + n > MAX_ATTACHMENT) {
                    return null;
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private Store imap(Account account) throws MessagingException {
        MailServers.Servers s = account.servers();
        Properties p = new Properties();
        String protocol = s.tls() ? "imaps" : "imap";
        p.put("mail.store.protocol", protocol);
        p.put("mail." + protocol + ".connectiontimeout", String.valueOf(TIMEOUT_MS));
        p.put("mail." + protocol + ".timeout", String.valueOf(TIMEOUT_MS));
        p.put("mail." + protocol + ".writetimeout", String.valueOf(TIMEOUT_MS));
        if (s.tls()) {
            p.put("mail.imaps.ssl.checkserveridentity", "true");
        }
        // Store returneres åpen; kalleren lukker den
        Store store = Session.getInstance(p).getStore(protocol);
        store.connect(s.imapHost(), s.imapPort(), account.username(), account.password());
        return store;
    }

    private Session smtpSession(Account account) {
        MailServers.Servers s = account.servers();
        Properties p = new Properties();
        boolean implicit = s.tls() && s.smtpPort() == 465;
        String protocol = implicit ? "smtps" : "smtp";
        p.put("mail.transport.protocol", protocol);
        p.put("mail." + protocol + ".auth", "true");
        p.put("mail." + protocol + ".connectiontimeout", String.valueOf(TIMEOUT_MS));
        p.put("mail." + protocol + ".timeout", String.valueOf(TIMEOUT_MS));
        p.put("mail." + protocol + ".writetimeout", String.valueOf(TIMEOUT_MS));
        if (implicit) {
            p.put("mail.smtps.ssl.checkserveridentity", "true");
        } else if (s.tls()) {
            p.put("mail.smtp.starttls.enable", "true");
            p.put("mail.smtp.starttls.required", "true");
            p.put("mail.smtp.ssl.checkserveridentity", "true");
        }
        return Session.getInstance(p);
    }

    /** Feil mot e-postserveren med en melding brukeren forstår. Inneholder aldri passord. */
    static final class MailProblem extends RuntimeException {
        final String code;

        MailProblem(String code, String message) {
            super(message);
            this.code = code;
        }

        static MailProblem from(Exception e, String what) {
            if (e instanceof AuthenticationFailedException) {
                return new MailProblem("MAIL_LOGIN_FAILED", what.equals("SMTP")
                    ? "Sending ble avvist. Sjekk at e-postkontoen kan sende med SMTP og at app-passordet er riktig."
                    : "Innloggingen ble avvist. Sjekk e-postadressen og app-passordet, og at IMAP er slått på.");
            }
            Throwable cause = e;
            while (cause != null) {
                if (cause instanceof java.net.UnknownHostException || cause instanceof java.net.ConnectException
                    || cause instanceof java.net.SocketTimeoutException) {
                    return new MailProblem("MAIL_UNREACHABLE", "Fikk ikke kontakt med " + what + "-serveren. Prøv igjen senere.");
                }
                if (cause instanceof javax.net.ssl.SSLException) {
                    return new MailProblem("MAIL_TLS", "Kunne ikke opprette en sikker forbindelse til " + what + "-serveren.");
                }
                cause = cause.getCause();
            }
            return new MailProblem("MAIL_FAILED", "E-postserveren svarte med en feil (" + what + "). Prøv igjen senere.");
        }
    }
}
