package no.aeregnskap.identity.internal;

import java.io.IOException;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Kjører foran alle andre filtre.
 *
 * <p>Avviser adresser med kodede tegn (f.eks. {@code /api/v1/%61uth/login}). Ingen av adressene våre trenger det,
 * og filtre som sammenligner adressen, som fartsgrensen, kunne ellers omgås.
 *
 * <p>Begrenser hvor mye som leses inn. Uten grense kunne noen få store forespørsler uten innlogging fylle minnet
 * og stoppe appen. Filopplasting har sin egen grense ({@code spring.servlet.multipart}).
 */
class RequestGuardFilter extends OncePerRequestFilter {

    static final int MAX_BODY = 1024 * 1024;
    /** Alt som kan kalles uten innlogging, er små JSON-dokumenter */
    static final int MAX_OPEN_BODY = 100 * 1024;

    private static final Set<String> UPLOADS = Set.of("/api/v1/vouchers", "/api/v1/invoices/settings/logo",
        "/api/v1/invoices/settings/letterhead");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.indexOf('%') >= 0 || path.indexOf(';') >= 0) {
            ApiExceptionHandler.write(response, 400, "INVALID_PATH", "Ugyldig adresse.");
            return;
        }
        if (UPLOADS.contains(path)) {
            chain.doFilter(request, response);
            return;
        }
        boolean open = path.startsWith("/api/v1/auth/") || path.startsWith("/api/v1/webhooks/")
            || path.startsWith("/webauthn/") || path.startsWith("/login/");
        int max = open ? MAX_OPEN_BODY : MAX_BODY;
        if (request.getContentLengthLong() > max) {
            response.setHeader("Connection", "close");
            ApiExceptionHandler.write(response, 413, "REQUEST_TOO_LARGE", "Forespørselen er for stor.");
            return;
        }
        chain.doFilter(new LimitedRequest(request, max), response);
    }

    /** Teller det som faktisk leses, for forespørsler som ikke oppgir størrelsen (chunked). */
    private static final class LimitedRequest extends HttpServletRequestWrapper {

        private final int max;
        private ServletInputStream limited;

        LimitedRequest(HttpServletRequest request, int max) {
            super(request);
            this.max = max;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (limited == null) {
                limited = new LimitedStream(super.getInputStream(), max);
            }
            return limited;
        }
    }

    private static final class LimitedStream extends ServletInputStream {

        private final ServletInputStream in;
        private long left;

        LimitedStream(ServletInputStream in, int max) {
            this.in = in;
            this.left = max;
        }

        private int count(int read) throws IOException {
            left -= Math.max(0, read);
            if (left < 0) {
                throw new IOException("Forespørselen er for stor");
            }
            return read;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            count(b < 0 ? 0 : 1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return count(in.read(b, off, len));
        }

        @Override
        public boolean isFinished() {
            return in.isFinished();
        }

        @Override
        public boolean isReady() {
            return in.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            in.setReadListener(listener);
        }
    }
}
