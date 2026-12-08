package no.aeregnskap.connections;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Recommand sitt API (https://docs.recommand.eu): HTTP Basic med nøkkel og hemmelighet.
 * Nøkkelen holdes bare i minnet mens kallet pågår og logges aldri.
 */
class RecommandClient {

    static final String NORWEGIAN_SCHEME = "0192";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Credentials(String apiKey, String apiSecret) {
        String basic() {
            return "Basic " + Base64.getEncoder().encodeToString((apiKey + ":" + apiSecret).getBytes(StandardCharsets.UTF_8));
        }
    }

    record RecommandCompany(String id, String name, String enterpriseNumber, boolean verified) {
    }

    record Sent(String documentId, String deliveryStatus) {
    }

    /** Svar som ikke er 2xx. {@code category} er Recommands feilkategori når den finnes. */
    static final class Failure extends RuntimeException {
        final int status;
        final String category;

        Failure(int status, String category, String message) {
            super(message);
            this.status = status;
            this.category = category;
        }
    }

    private final HttpClient http;
    private final String baseUrl;

    RecommandClient(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** {@code true} når nøkkelen er gyldig */
    boolean verify(Credentials c) {
        var r = call(c, "GET", "/api/core/auth/verify", null);
        if (r.statusCode() == 401 || r.statusCode() == 403) {
            return false;
        }
        ensureOk(r);
        return true;
    }

    /** Foretakene i Recommand-teamet med dette org.nr. */
    List<RecommandCompany> companies(Credentials c, String orgNumber) {
        var r = call(c, "GET", "/api/v1/companies?enterpriseNumber=" + URLEncoder.encode(orgNumber, StandardCharsets.UTF_8), null);
        ensureOk(r);
        List<RecommandCompany> out = new ArrayList<>();
        JsonNode list = JSON.readTree(r.body()).path("companies");
        for (JsonNode n : list) {
            out.add(new RecommandCompany(n.path("id").asString(), n.path("name").asString(),
                n.path("enterpriseNumber").asString(), n.path("isVerified").asBoolean(false)));
        }
        return out;
    }

    /** Testmiljø (playground) sender ingenting ut i Peppol-nettverket */
    boolean playground(Credentials c) {
        var r = call(c, "GET", "/api/v1/playgrounds/current", null);
        if (r.statusCode() == 404) {
            return false;
        }
        ensureOk(r);
        JsonNode n = JSON.readTree(r.body());
        return n.path("playground").path("isPlayground").asBoolean(true);
    }

    boolean recipientExists(Credentials c, String peppolId) {
        var r = call(c, "POST", "/api/v1/verify", Map.of("peppolAddress", peppolId));
        ensureOk(r);
        return JSON.readTree(r.body()).path("isValid").asBoolean(false);
    }

    /** Sender ferdig EHF (UBL) som den er; Recommand validerer før sending */
    Sent sendXml(Credentials c, String companyId, String recipient, String xml) {
        var r = call(c, "POST", "/api/v1/" + URLEncoder.encode(companyId, StandardCharsets.UTF_8) + "/send",
            Map.of("recipient", recipient, "documentType", "xml", "document", xml));
        ensureOk(r);
        JsonNode n = JSON.readTree(r.body());
        return new Sent(n.path("id").asString(), n.path("deliveryStatus").isNull() ? null : n.path("deliveryStatus").asString());
    }

    record DeliveryStatus(String status, String failure) {
    }

    /** Leveringsstatus for et sendt dokument: pending, delivered, failed eller {@code null} når ukjent */
    DeliveryStatus documentStatus(Credentials c, String documentId) {
        var r = call(c, "GET", "/api/v1/documents/" + URLEncoder.encode(documentId, StandardCharsets.UTF_8), null);
        ensureOk(r);
        return parseStatus(JSON.readTree(r.body()));
    }

    static DeliveryStatus parseStatus(JsonNode root) {
        JsonNode doc = root.has("document") ? root.get("document") : root;
        String status = text(doc.path("deliveryStatus"));
        if (status == null) {
            status = text(root.path("deliveryStatus"));
        }
        String failure = null;
        JsonNode deliveries = doc.has("deliveries") ? doc.path("deliveries") : root.path("deliveries");
        boolean anyFailed = false;
        boolean anyDelivered = false;
        for (JsonNode d : deliveries) {
            String s = text(d.path("status"));
            if ("failed".equals(s)) {
                anyFailed = true;
                if (failure == null) {
                    failure = text(d.path("failure").path("message"));
                }
            } else if ("delivered".equals(s)) {
                anyDelivered = true;
            }
        }
        if (status == null) {
            status = anyDelivered ? "delivered" : anyFailed ? "failed" : deliveries.isEmpty() ? null : "pending";
        }
        return new DeliveryStatus(status, failure);
    }

    private static String text(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asString();
    }

    /** Lager webhook for foretaket hos Recommand. Returnerer webhookens id. */
    String createWebhook(Credentials c, String url, String companyId, String secret) {
        var r = call(c, "POST", "/api/v1/webhooks", Map.of("url", url, "companyId", companyId, "secret", secret));
        ensureOk(r);
        JsonNode n = JSON.readTree(r.body());
        String id = text(n.path("webhook").path("id"));
        return id != null ? id : text(n.path("id"));
    }

    void deleteWebhook(Credentials c, String webhookId) {
        var r = call(c, "DELETE", "/api/v1/webhooks/" + URLEncoder.encode(webhookId, StandardCharsets.UTF_8), null);
        if (r.statusCode() != 404) {
            ensureOk(r);
        }
    }

    private HttpResponse<String> call(Credentials c, String method, String path, Object body) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", c.basic())
                .header("Accept", "application/json");
            if (body == null) {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            throw new Failure(0, "transport", "Fikk ikke kontakt med Recommand. Prøv igjen senere.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(0, "transport", "Avbrutt.");
        }
    }

    private static void ensureOk(HttpResponse<String> r) {
        int s = r.statusCode();
        if (s >= 200 && s < 300) {
            return;
        }
        String category = null;
        String message = null;
        try {
            JsonNode n = JSON.readTree(r.body());
            category = n.path("deliveryFailure").path("category").asString(null);
            JsonNode errors = n.path("errors");
            if (errors.isObject()) {
                for (var e : errors.properties()) {
                    JsonNode first = e.getValue().isArray() && !e.getValue().isEmpty() ? e.getValue().get(0) : e.getValue();
                    message = (e.getKey().equals("root") ? "" : e.getKey() + ": ") + first.asString();
                    break;
                }
            } else if (n.path("error").isString()) {
                message = n.path("error").asString();
            }
        } catch (RuntimeException ignored) {
            // svaret var ikke JSON
        }
        throw new Failure(s, category, message == null ? "Recommand svarte med feil " + s + "." : message);
    }
}
