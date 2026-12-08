package no.aeregnskap.connections;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.company.CompanyProfiles;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Foretakets egen Recommand-konto for EHF. Nøkkelen sjekkes mot Recommand før den lagres. Når appen har en offentlig
 * adresse, registreres en webhook så leveringsstatus kommer med en gang; ellers (og i tillegg) sjekker en jobb.
 */
@Service
class EhfConnections {

    static final String FEATURE = "ehf";
    static final String WEBHOOK_PATH = "/api/v1/webhooks/recommand/";
    private static final Logger log = LoggerFactory.getLogger(EhfConnections.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record View(boolean connected, String apiKeyHint, String recommandCompany, Boolean playground, Boolean verified,
                OffsetDateTime connectedAt, Integer version, int usedThisMonth, int monthlyLimit, boolean webhook) {
        static final View NONE = new View(false, null, null, null, null, null, null, 0, 25, false);
    }

    record Request(String apiKey, String apiSecret) {
    }

    record LimitRequest(Integer monthlyLimit) {
    }

    private final CompanyContext context;
    private final CompanyProfiles profiles;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final SecretCipher cipher;
    private final RecommandClient recommand;
    private final AuditLog audit;
    private final FeatureService features;
    private final ApplicationEventPublisher events;
    private final String publicUrl;

    EhfConnections(CompanyContext context, CompanyProfiles profiles, JdbcClient jdbc, TransactionTemplate transaction,
                   SecretCipher cipher, RecommandClient recommand, AuditLog audit, FeatureService features,
                   ApplicationEventPublisher events, @Value("${regnskap.public-url:}") String publicUrl) {
        this.context = context;
        this.profiles = profiles;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.cipher = cipher;
        this.recommand = recommand;
        this.audit = audit;
        this.features = features;
        this.events = events;
        this.publicUrl = publicUrl == null ? "" : publicUrl.strip().replaceAll("/+$", "");
    }

    View get() {
        return inCompany(company -> view());
    }

    View save(Request r) {
        String key = r.apiKey() == null ? "" : r.apiKey().strip();
        String secret = r.apiSecret() == null ? "" : r.apiSecret().strip();
        if (!key.matches("[A-Za-z0-9_-]{4,200}")) {
            throw ApiProblem.invalid("INVALID_API_KEY", "Lim inn API-nøkkelen fra Recommand (starter med key_).");
        }
        if (!secret.matches("[A-Za-z0-9_-]{4,500}")) {
            throw ApiProblem.invalid("INVALID_API_SECRET", "Lim inn hemmeligheten fra Recommand (starter med secret_).");
        }
        record Before(UUID company, String org, Optional<CompanyEhf.Account> account, String webhookId) { }
        Before before = inCompany(company -> new Before(company, profiles.current().orgNumber(), account(),
            jdbc.sql("SELECT webhook_id FROM company_ehf_connections WHERE company_id = current_company_id()")
                .query(String.class).optional().orElse(null)));
        String org = before.org();
        var credentials = new RecommandClient.Credentials(key, secret);
        RecommandClient.RecommandCompany match;
        boolean playground;
        try {
            if (!recommand.verify(credentials)) {
                throw ApiProblem.invalid("RECOMMAND_KEY_REJECTED", "Recommand godtok ikke nøkkelen. Sjekk at du har limt inn både nøkkel og hemmelighet.");
            }
            match = recommand.companies(credentials, org).stream().filter(c -> org.equals(c.enterpriseNumber())).findFirst()
                .orElseThrow(() -> ApiProblem.invalid("RECOMMAND_COMPANY_MISSING",
                    "Fant ikke foretaket med org.nr. " + org + " i Recommand-kontoen. Legg det til under Companies hos Recommand først."));
            playground = recommand.playground(credentials);
        } catch (RecommandClient.Failure e) {
            throw ApiProblem.invalid("RECOMMAND_UNAVAILABLE", e.getMessage());
        }
        // Gammel webhook fjernes; ny lages når appen har en offentlig adresse
        if (before.webhookId() != null && before.account().isPresent()) {
            deleteWebhookQuietly(before.account().get().credentials(), before.webhookId());
        }
        String token = null;
        String webhookSecret = null;
        String webhookId = null;
        if (webhooksPossible()) {
            token = random(32);
            webhookSecret = random(32);
            try {
                webhookId = recommand.createWebhook(credentials, publicUrl + WEBHOOK_PATH + token, match.id(), webhookSecret);
            } catch (RecommandClient.Failure e) {
                log.info("Kunne ikke registrere webhook hos Recommand: status={}", e.status);
                token = null;
                webhookSecret = null;
            }
        }
        String hint = key.length() <= 8 ? key : key.substring(0, 4) + "…" + key.substring(key.length() - 4);
        String finalToken = token;
        byte[] secretEnc = webhookSecret == null ? null : cipher.encrypt(webhookSecret, before.company());
        String finalWebhookId = webhookId;
        return inCompany(company -> {
            byte[] encrypted = cipher.encrypt(key + "\n" + secret, company);
            jdbc.sql("""
                INSERT INTO company_ehf_connections (company_id, credentials_enc, api_key_hint, recommand_company_id,
                    recommand_company, playground, verified, webhook_id, webhook_token, webhook_secret_enc)
                VALUES (current_company_id(), ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (company_id) DO UPDATE SET credentials_enc = EXCLUDED.credentials_enc,
                    api_key_hint = EXCLUDED.api_key_hint, recommand_company_id = EXCLUDED.recommand_company_id,
                    recommand_company = EXCLUDED.recommand_company, playground = EXCLUDED.playground,
                    verified = EXCLUDED.verified, webhook_id = EXCLUDED.webhook_id, webhook_token = EXCLUDED.webhook_token,
                    webhook_secret_enc = EXCLUDED.webhook_secret_enc, updated_at = now(),
                    version = company_ehf_connections.version + 1
                """).params(encrypted, hint, match.id(), match.name().isBlank() ? org : match.name(), playground,
                    match.verified(), finalWebhookId, finalToken, secretEnc)
                .update();
            audit.record(AuditEvent.of("EHF_ACCOUNT_CONNECTED").company(company).actor(actor())
                .detail("playground", String.valueOf(playground)).detail("webhook", String.valueOf(finalWebhookId != null)));
            return view();
        });
    }

    View setLimit(LimitRequest r) {
        int limit = r.monthlyLimit() == null ? 0 : r.monthlyLimit();
        if (limit < 1 || limit > 100000) {
            throw ApiProblem.invalid("INVALID_LIMIT", "Skriv inn hvor mange dokumenter planen din har per måned.");
        }
        return inCompany(company -> {
            if (jdbc.sql("UPDATE company_ehf_connections SET monthly_limit = ?, updated_at = now() WHERE company_id = current_company_id()")
                    .param(limit).update() == 0) {
                throw ApiProblem.conflict("NOT_CONNECTED", "Koble til Recommand først.");
            }
            return view();
        });
    }

    View remove() {
        record Old(Optional<CompanyEhf.Account> account, String webhookId) { }
        Old old = inCompany(company -> new Old(account(), jdbc.sql(
                "SELECT webhook_id FROM company_ehf_connections WHERE company_id = current_company_id()")
            .query(String.class).optional().orElse(null)));
        if (old.webhookId() != null && old.account().isPresent()) {
            deleteWebhookQuietly(old.account().get().credentials(), old.webhookId());
        }
        return inCompany(company -> {
            if (jdbc.sql("DELETE FROM company_ehf_connections WHERE company_id = current_company_id()").update() > 0) {
                audit.record(AuditEvent.of("EHF_ACCOUNT_DISCONNECTED").company(company).actor(actor()));
            }
            return view();
        });
    }

    /** Konto for innlogget foretak eller jobbens foretak (kalles med foretaket satt) */
    Optional<CompanyEhf.Account> account() {
        UUID company = jdbc.sql("SELECT current_company_id()").query(UUID.class).optional().orElse(null);
        if (company == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT credentials_enc, recommand_company_id, playground FROM company_ehf_connections"
                + " WHERE company_id = current_company_id()")
            .query((rs, n) -> {
                String[] parts = cipher.decrypt(rs.getBytes(1), company).split("\n", 2);
                return new CompanyEhf.Account(new RecommandClient.Credentials(parts[0], parts[1]), rs.getString(2), rs.getBoolean(3));
            }).optional();
    }

    /** Teller et sendt dokument mot månedsgrensen (kalles med foretaket satt) */
    void recordUsage(String documentId, boolean playground) {
        jdbc.sql("INSERT INTO ehf_usage (company_id, document_id, playground) VALUES (current_company_id(), ?, ?) ON CONFLICT DO NOTHING")
            .params(documentId, playground).update();
    }

    /**
     * Webhook fra Recommand. Tokenet i adressen finner foretaket; signaturen (HMAC-SHA256 av rå body) må stemme
     * med foretakets webhook-hemmelighet. Returnerer HTTP-status.
     */
    int webhook(String token, byte[] body, String signature) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,64}") || body == null || body.length > 100_000) {
            return 404;
        }
        Integer status = transaction.execute(tx -> {
            UUID company = jdbc.sql("SELECT ehf_webhook_company(?)").param(token).query(UUID.class).optional().orElse(null);
            if (company == null) {
                return 404;
            }
            context.enterForJob(company);
            byte[] secretEnc = jdbc.sql("SELECT webhook_secret_enc FROM company_ehf_connections WHERE company_id = current_company_id()")
                .query(byte[].class).optional().orElse(null);
            if (secretEnc == null || !validSignature(cipher.decrypt(secretEnc, company), body, signature)) {
                return 401;
            }
            JsonNode event;
            try {
                event = JSON.readTree(body);
            } catch (RuntimeException e) {
                return 400;
            }
            String type = event.path("eventType").asString("");
            String documentId = event.path("documentId").asString(null);
            if (documentId == null || !(type.equals("document.delivery_status_changed") || type.equals("document.sent"))) {
                return 200; // andre hendelser brukes ikke ennå
            }
            String channel = event.path("channel").asString("peppol");
            String s = event.path("status").isMissingNode() ? event.path("deliveryStatus").asString(null) : event.path("status").asString(null);
            if (!"peppol".equals(channel) || s == null) {
                return 200;
            }
            String error = event.path("failure").path("message").asString(null);
            publish(company, "recommand:" + documentId, s, error);
            return 200;
        });
        return status == null ? 500 : status;
    }

    /** Ny status (pending, delivered, failed) inn til faktureringen. Kalles med foretaket satt. */
    void publish(UUID company, String reference, String recommandStatus, String error) {
        String status = switch (recommandStatus) {
            case "delivered" -> "DELIVERED";
            case "failed" -> "FAILED";
            default -> "PENDING";
        };
        events.publishEvent(new EhfDeliveryUpdate(reference, status,
            error == null ? null : error.substring(0, Math.min(error.length(), 400))));
    }

    static boolean validSignature(String secret, byte[] body, String header) {
        if (header == null || !header.startsWith("sha256=")) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = HexFormat.of().formatHex(mac.doFinal(body)).getBytes(StandardCharsets.US_ASCII);
            byte[] given = header.substring(7).strip().toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
            return MessageDigest.isEqual(expected, given);
        } catch (java.security.GeneralSecurityException e) {
            return false;
        }
    }

    private boolean webhooksPossible() {
        return publicUrl.startsWith("https://") && !publicUrl.startsWith("https://localhost");
    }

    private void deleteWebhookQuietly(RecommandClient.Credentials c, String webhookId) {
        try {
            recommand.deleteWebhook(c, webhookId);
        } catch (RecommandClient.Failure e) {
            log.info("Kunne ikke slette gammel webhook hos Recommand: status={}", e.status);
        }
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private View view() {
        int used = jdbc.sql("""
            SELECT count(*) FROM ehf_usage WHERE company_id = current_company_id() AND NOT playground
              AND sent_at >= date_trunc('month', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo'""")
            .query(Integer.class).single();
        return jdbc.sql("SELECT * FROM company_ehf_connections WHERE company_id = current_company_id()")
            .query((rs, n) -> new View(true, rs.getString("api_key_hint"), rs.getString("recommand_company"),
                rs.getBoolean("playground"), rs.getBoolean("verified"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getInt("version"), used, rs.getInt("monthly_limit"), rs.getString("webhook_id") != null))
            .optional().orElse(new View(false, null, null, null, null, null, null, used, 25, false));
    }

    private <T> T inCompany(java.util.function.Function<UUID, T> work) {
        return context.withApprovedCompany(company -> {
            if (!features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(company);
        });
    }

    private static UUID actor() {
        return CurrentUsers.current().map(u -> u.id()).orElse(null);
    }
}
