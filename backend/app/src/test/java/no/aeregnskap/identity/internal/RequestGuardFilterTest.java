package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestGuardFilterTest {

    private final RequestGuardFilter filter = new RequestGuardFilter();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/%61uth/login", "/api/v1/auth/%72egister", "/%61pi/v1/invoices", "/api/v1/auth;x/login"})
    void kodedeAdresserAvvises(String path) throws Exception {
        filter.doFilter(new MockHttpServletRequest("POST", path), response, chain);
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(chain.getRequest()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/login", "/api/v1/webhooks/recommand/abc", "/login/webauthn"})
    void storForespørselUtenInnloggingAvvisesFørDenLeses(String path) throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.setContent(new byte[RequestGuardFilter.MAX_OPEN_BODY + 1]);
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void ukjentStørrelseStoppesUnderLesing() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/login") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        request.setContent(new byte[RequestGuardFilter.MAX_OPEN_BODY + 1]);
        filter.doFilter(request, response, chain);
        var passed = (HttpServletRequest) chain.getRequest();
        assertThatThrownBy(() -> passed.getInputStream().readAllBytes()).isInstanceOf(IOException.class);
    }

    @Test
    void vanligForespørselOgFilopplastingSlipperGjennom() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setContent(new byte[RequestGuardFilter.MAX_OPEN_BODY]);
        filter.doFilter(request, response, chain);
        assertThat(((HttpServletRequest) chain.getRequest()).getInputStream().readAllBytes()).hasSize(RequestGuardFilter.MAX_OPEN_BODY);

        var upload = new MockHttpServletRequest("POST", "/api/v1/vouchers");
        upload.setContent(new byte[5 * 1024 * 1024]);
        var uploadChain = new MockFilterChain();
        filter.doFilter(upload, new MockHttpServletResponse(), uploadChain);
        assertThat(uploadChain.getRequest()).isNotNull();
    }
}
