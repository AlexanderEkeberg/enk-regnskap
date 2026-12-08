package no.aeregnskap;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Lokal etterligning av Recommand sitt API for tester. Startes én gang for hele testkjøringen. */
public final class FakeRecommand {

    public static final String KEY = "key_test123";
    public static final String SECRET = "secret_test456";
    public static final Set<String> COMPANIES = ConcurrentHashMap.newKeySet();
    public static final List<String> SENT = new CopyOnWriteArrayList<>();
    /** Leveringsstatus per dokument-id som GET /api/v1/documents/{id} skal svare med (standard: pending) */
    public static final java.util.Map<String, String> STATUS = new ConcurrentHashMap<>();
    public static final List<String> WEBHOOKS = new CopyOnWriteArrayList<>();
    private static final String AUTH = "Basic " + Base64.getEncoder().encodeToString((KEY + ":" + SECRET).getBytes(StandardCharsets.UTF_8));
    private static HttpServer server;

    private FakeRecommand() {
    }

    public static synchronized String baseUrl() {
        if (server == null) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/", FakeRecommand::handle);
            server.start();
        }
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String query = x.getRequestURI().getQuery();
        String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!AUTH.equals(x.getRequestHeaders().getFirst("Authorization"))) {
            reply(x, 401, "{\"success\":false,\"errors\":{\"root\":[\"Unauthorized\"]}}");
            return;
        }
        switch (path) {
            case "/api/core/auth/verify" -> reply(x, 200, "{\"success\":true}");
            case "/api/v1/companies" -> {
                String org = query == null ? "" : query.replace("enterpriseNumber=", "");
                reply(x, 200, COMPANIES.contains(org)
                    ? "{\"success\":true,\"companies\":[{\"id\":\"c_" + org + "\",\"name\":\"Demoforetak ENK\",\"enterpriseNumber\":\""
                        + org + "\",\"isVerified\":true}]}"
                    : "{\"success\":true,\"companies\":[]}");
            }
            case "/api/v1/playgrounds/current" -> reply(x, 404, "{\"success\":false,\"errors\":{\"root\":[\"Not a playground\"]}}");
            case "/api/v1/webhooks" -> {
                WEBHOOKS.add(body);
                reply(x, 200, "{\"success\":true,\"webhook\":{\"id\":\"wh_" + WEBHOOKS.size() + "\"}}");
            }
            case "/api/v1/verify" -> reply(x, 200, "{\"success\":true,\"isValid\":" + !body.contains("0192:000000000") + "}");
            default -> {
                if (path.startsWith("/api/v1/webhooks/") && "DELETE".equals(x.getRequestMethod())) {
                    reply(x, 200, "{\"success\":true}");
                } else if (path.startsWith("/api/v1/documents/doc_")) {
                    String id = path.substring("/api/v1/documents/".length());
                    String st = STATUS.getOrDefault(id, "pending");
                    reply(x, 200, "{\"success\":true,\"document\":{\"id\":\"" + id + "\",\"deliveryStatus\":\"" + st
                        + "\",\"deliveries\":[{\"channel\":\"peppol\",\"status\":\"" + st + "\",\"failure\":"
                        + ("failed".equals(st) ? "{\"category\":\"transport\",\"message\":\"Mottaker svarte ikke\"}" : "null") + "}]}}");
                } else if (path.startsWith("/api/v1/c_") && path.endsWith("/send") && "POST".equals(x.getRequestMethod())) {
                    SENT.add(path + "\n" + body);
                    reply(x, 200, "{\"success\":true,\"id\":\"doc_" + SENT.size() + "\",\"deliveryStatus\":\"pending\"}");
                } else {
                    reply(x, 404, "{\"success\":false,\"errors\":{\"root\":[\"Not found\"]}}");
                }
            }
        }
    }

    private static void reply(HttpExchange x, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}
