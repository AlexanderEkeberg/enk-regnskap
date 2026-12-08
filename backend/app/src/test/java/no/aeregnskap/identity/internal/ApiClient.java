package no.aeregnskap.identity.internal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import jakarta.servlet.http.Cookie;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Oppfører seg som en nettleser mot API-et: tar vare på cookies (økt, CSRF, enhet), sender
 * CSRF-header og har sin egen IP-adresse (så frekvensbegrensningen ikke deles mellom tester).
 */
class ApiClient {

    record Response(int status, JsonNode json, java.util.List<String> setCookies) {
        String code() {
            return json == null || json.get("code") == null ? null : json.get("code").asString();
        }

        String next() {
            return json == null || json.get("next") == null ? null : json.get("next").asString();
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final MockMvc mvc;
    private final Map<String, Cookie> cookies = new LinkedHashMap<>();
    final String ip;
    boolean sendCsrf = true;

    ApiClient(MockMvc mvc) {
        this.mvc = mvc;
        var r = ThreadLocalRandom.current();
        this.ip = "10." + r.nextInt(1, 250) + "." + r.nextInt(1, 250) + "." + r.nextInt(1, 250);
    }

    Response get(String path) {
        return perform(MockMvcRequestBuilders.get(path));
    }

    Response post(String path) {
        return post(path, null);
    }

    Response post(String path, Object body) {
        if (sendCsrf && !cookies.containsKey("XSRF-TOKEN")) {
            get("/api/v1/auth/csrf");
        }
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.post(path);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
        }
        if (sendCsrf && cookies.containsKey("XSRF-TOKEN")) {
            req.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
        }
        return perform(req);
    }

    Response delete(String path) {
        if (sendCsrf && !cookies.containsKey("XSRF-TOKEN")) {
            get("/api/v1/auth/csrf");
        }
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.delete(path);
        if (sendCsrf && cookies.containsKey("XSRF-TOKEN")) {
            req.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
        }
        return perform(req);
    }

    Response put(String path, Object body) {
        if (sendCsrf && !cookies.containsKey("XSRF-TOKEN")) {
            get("/api/v1/auth/csrf");
        }
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.put(path)
            .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
        if (sendCsrf && cookies.containsKey("XSRF-TOKEN")) {
            req.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
        }
        return perform(req);
    }

    /** Laster opp en fil som multipart/form-data i feltet «file» */
    Response upload(String path, String filename, String contentType, byte[] content) {
        if (sendCsrf && !cookies.containsKey("XSRF-TOKEN")) {
            get("/api/v1/auth/csrf");
        }
        var req = MockMvcRequestBuilders.multipart(path)
            .file(new org.springframework.mock.web.MockMultipartFile("file", filename, contentType, content));
        if (sendCsrf && cookies.containsKey("XSRF-TOKEN")) {
            req.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
        }
        return perform(req);
    }

    /** Henter et binært svar (f.eks. PDF). Feiler hvis status ikke er 200. */
    byte[] bytes(String path) {
        var req = MockMvcRequestBuilders.get(path).secure(true).header("X-Forwarded-For", ip)
            .header("User-Agent", "Testnettleser/1.0 (" + ip + ")");
        if (!cookies.isEmpty()) {
            req.cookie(cookies.values().toArray(Cookie[]::new));
        }
        try {
            var res = mvc.perform(req).andReturn().getResponse();
            if (res.getStatus() != 200) {
                throw new AssertionError("Status " + res.getStatus() + " for " + path);
            }
            return res.getContentAsByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Henter et svar som ikke er JSON (f.eks. CSV) som tekst */
    String text(String path) {
        var req = MockMvcRequestBuilders.get(path).secure(true).header("X-Forwarded-For", ip)
            .header("User-Agent", "Testnettleser/1.0 (" + ip + ")");
        if (!cookies.isEmpty()) {
            req.cookie(cookies.values().toArray(Cookie[]::new));
        }
        try {
            var res = mvc.perform(req).andReturn().getResponse();
            res.setCharacterEncoding("UTF-8");
            return res.getStatus() + "\n" + res.getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    boolean hasCookie(String name) {
        return cookies.containsKey(name);
    }

    void setCookie(String name, String value) {
        cookies.put(name, new Cookie(name, value));
    }

    void dropCookie(String name) {
        cookies.remove(name);
    }

    private Response perform(org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder<?> req) {
        req.secure(true)
            .header("X-Forwarded-For", ip)
            .header("User-Agent", "Testnettleser/1.0 (" + ip + ")");
        if (!cookies.isEmpty()) {
            req.cookie(cookies.values().toArray(Cookie[]::new));
        }
        try {
            MockHttpServletResponse res = mvc.perform(req).andReturn().getResponse();
            for (Cookie c : res.getCookies()) {
                if (c.getMaxAge() == 0) {
                    cookies.remove(c.getName());
                } else {
                    cookies.put(c.getName(), c);
                }
            }
            String body = res.getContentAsString();
            JsonNode json = body.isBlank() ? null : JSON.readTree(body);
            return new Response(res.getStatus(), json, res.getHeaders("Set-Cookie"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
