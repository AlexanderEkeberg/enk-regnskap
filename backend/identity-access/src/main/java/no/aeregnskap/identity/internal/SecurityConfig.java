package no.aeregnskap.identity.internal;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity;
import org.springframework.security.web.webauthn.api.UserVerificationRequirement;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationFilter;
import org.springframework.security.web.webauthn.management.JdbcPublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.JdbcUserCredentialRepository;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.identity.RateLimitStatistics;
import no.aeregnskap.platform.SystemNotices;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import no.aeregnskap.platform.DemoValue;
import no.aeregnskap.platform.mail.Mailer;

/**
 * Sikkerhetsoppsettet. Alt er stengt ({@code denyAll}) til det eksplisitt åpnes her.
 * Innlogging: passkey (Spring Security WebAuthn), eller passord + TOTP i to steg via egne endepunkter.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityContextRepository contextRepository,
                                            AuthSessions sessions, AuditLog audit, WebAuthnHandlers webAuthnHandlers,
                                            @Value("${regnskap.security.webauthn.rp-id}") String rpId,
                                            @Value("${regnskap.security.webauthn.origins}") Set<String> origins,
                                            @Value("${regnskap.monitoring.token:}") String monitoringToken,
                                            SystemNotices notices)
            throws Exception {
        AuthorizationManager<RequestAuthorizationContext> passkeyRegistration = (authentication, context) -> {
            if (authentication.get() instanceof AppAuthentication app) {
                if (app.stage() == AuthStage.SETUP || app.stage() == AuthStage.RECOVERY) {
                    return new AuthorizationDecision(true);
                }
                if (app.stage() == AuthStage.FULL) {
                    return new AuthorizationDecision(sessions.hasRecentStepUp(context.getRequest()));
                }
            }
            return new AuthorizationDecision(false);
        };

        AuthorizationManager<RequestAuthorizationContext> passkeyOperator = (authentication, context) -> {
            if (!(authentication.get() instanceof AppAuthentication app)
                    || app.stage() != AuthStage.FULL || !"OPERATOR".equals(app.user().role())) {
                return new AuthorizationDecision(false);
            }
            var session = context.getRequest().getSession(false);
            return new AuthorizationDecision(session != null && "PASSKEY".equals(session.getAttribute(AuthSessions.ATTR_LOGIN_METHOD)));
        };

        http
            .securityContext(c -> c.securityContextRepository(contextRepository))
            // Webhooks fra Recommand har ingen økt; de sjekkes med HMAC-signatur i stedet
            .csrf(csrf -> csrf.spa().ignoringRequestMatchers("/api/v1/webhooks/recommand/*"))
            .requestCache(cache -> cache.disable())
            .httpBasic(basic -> basic.disable())
            .formLogin(form -> form.disable())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/actuator/health/monitoring", "/actuator/health/monitoring/**")
                    .access((authentication, context) -> new AuthorizationDecision(
                        MonitoringAuthorization.matches(monitoringToken, context.getRequest().getHeader("Authorization"))))
                .requestMatchers("/actuator/health/monitoring", "/actuator/health/monitoring/**").denyAll()
                .requestMatchers(HttpMethod.GET, "/api/health", "/actuator/health", "/actuator/health/readiness",
                    "/actuator/health/liveness").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/auth/status", "/api/v1/auth/csrf").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/recommand/*").permitAll()
                .requestMatchers(HttpMethod.POST,
                    "/api/v1/auth/register", "/api/v1/auth/verify-email", "/api/v1/auth/verify-email/resend",
                    "/api/v1/auth/login", "/api/v1/auth/login/second-factor", "/api/v1/auth/unlock",
                    "/api/v1/auth/logout", "/api/v1/auth/operator-enrollment",
                    "/api/v1/auth/recovery/request", "/api/v1/auth/recovery/status", "/api/v1/auth/recovery/stop", "/api/v1/auth/recovery/redeem",
                    "/webauthn/authenticate/options", "/login/webauthn").permitAll()
                .requestMatchers(HttpMethod.POST, "/webauthn/register/options", "/webauthn/register").access(passkeyRegistration)
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/recovery/setup/password", "/api/v1/auth/recovery/setup/totp",
                    "/api/v1/auth/recovery/setup/totp/confirm", "/api/v1/auth/recovery/setup/finish").hasAuthority("STAGE_RECOVERY")
                .requestMatchers("/api/v1/security/totp/**", "/api/v1/security/setup/**")
                    .hasAnyAuthority("STAGE_SETUP", "ROLE_USER", "ROLE_OPERATOR")
                .requestMatchers("/api/v1/security/**").hasAnyRole("USER", "OPERATOR")
                .requestMatchers(HttpMethod.GET, "/api/v1/company", "/api/v1/company/onboarding",
                    "/api/v1/company/features", "/api/v1/company/activity", "/api/v1/company/setup-guide").hasRole("USER")
                .requestMatchers(HttpMethod.PUT, "/api/v1/company/setup-guide").hasRole("USER")
                // Tilkoblinger: foretakets egen e-post
                .requestMatchers(HttpMethod.GET, "/api/v1/connections/mail", "/api/v1/connections/ehf").hasRole("USER")
                .requestMatchers(HttpMethod.PUT, "/api/v1/connections/mail", "/api/v1/connections/ehf").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/connections/mail/remove", "/api/v1/connections/mail/fetch",
                    "/api/v1/connections/ehf/remove", "/api/v1/connections/ehf/limit").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/company/lookup", "/api/v1/company/onboarding").hasRole("USER")
                // Forretningsdata (fase B). Foretaket utledes alltid fra økten; tilgang mellom foretak stoppes av RLS.
                .requestMatchers(HttpMethod.GET, "/api/v1/customers", "/api/v1/customers/*", "/api/v1/suppliers", "/api/v1/suppliers/*",
                    "/api/v1/services", "/api/v1/services/*", "/api/v1/accounting/*", "/api/v1/accounting/vat-returns/*/*",
                    "/api/v1/invoices", "/api/v1/invoices/*", "/api/v1/invoices/*/pdf", "/api/v1/invoices/*/ehf",
                    "/api/v1/invoices/settings/logo", "/api/v1/invoices/settings/preview",
                    "/api/v1/vouchers", "/api/v1/vouchers/accounts", "/api/v1/vouchers/exchange-rate", "/api/v1/vouchers/used-accounts", "/api/v1/vouchers/*", "/api/v1/vouchers/*/file", "/api/v1/vouchers/*/preview",
                    "/api/v1/vouchers/*/preview/*").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/accounting/vat-returns/*/*/delivered", "/api/v1/accounting/vat-returns/*/*/paid",
                    "/api/v1/accounting/vat-returns/*/*/paid/undo", "/api/v1/customers", "/api/v1/customers/lookup", "/api/v1/customers/*/archive", "/api/v1/customers/*/restore", "/api/v1/suppliers", "/api/v1/suppliers/lookup", "/api/v1/suppliers/*/archive", "/api/v1/suppliers/*/restore",
                    "/api/v1/services", "/api/v1/services/*/archive",
                    "/api/v1/invoices", "/api/v1/invoices/*/issue", "/api/v1/invoices/*/credit",
                    "/api/v1/invoices/*/resend", "/api/v1/invoices/*/paid", "/api/v1/invoices/*/paid/undo",
                    "/api/v1/invoices/settings/logo", "/api/v1/invoices/settings/logo/remove",
                    "/api/v1/invoices/settings/letterhead", "/api/v1/invoices/settings/letterhead/remove",
                    "/api/v1/vouchers", "/api/v1/vouchers/*/post", "/api/v1/vouchers/*/pay", "/api/v1/vouchers/*/reverse",
                    "/api/v1/vouchers/reject", "/api/v1/vouchers/restore",
                    "/api/v1/vouchers/*/extract").hasRole("USER")
                .requestMatchers(HttpMethod.PUT, "/api/v1/accounting/vat-terms", "/api/v1/vouchers/*", "/api/v1/customers/*", "/api/v1/suppliers/*", "/api/v1/services/*", "/api/v1/invoices/*").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/invoices/*").hasRole("USER")
                .requestMatchers(HttpMethod.GET, "/api/v1/operations", "/api/v1/operations/events").access(passkeyOperator)
                .requestMatchers(HttpMethod.POST, "/api/v1/operations/review", "/api/v1/operations/feature",
                    "/api/v1/operations/accounts/*/block", "/api/v1/operations/accounts/*/unblock",
                    "/api/v1/operations/accounts/*/unlock", "/api/v1/operations/accounts/*/logout",
                    "/api/v1/operations/accounts/*/delete",
                    "/api/v1/operations/maintenance", "/api/v1/operations/outbox/*/retry",
                    "/api/v1/operations/recoveries/*/confirm", "/api/v1/operations/recoveries/*/stop",
                    "/api/v1/operations/jobs/*/run").access(passkeyOperator)
                .anyRequest().denyAll())
            .webAuthn(webAuthn -> webAuthn
                .rpName("AE Regnskap")
                .rpId(rpId)
                .allowedOrigins(origins)
                .disableDefaultRegistrationPage(true)
                .withObjectPostProcessor(new ObjectPostProcessor<WebAuthnAuthenticationFilter>() {
                    @Override
                    public <O extends WebAuthnAuthenticationFilter> O postProcess(O filter) {
                        filter.setAuthenticationSuccessHandler(webAuthnHandlers);
                        filter.setAuthenticationFailureHandler(webAuthnHandlers);
                        return filter;
                    }
                }))
            .logout(logout -> logout
                .logoutUrl("/api/v1/auth/logout")
                .addLogoutHandler((request, response, authentication) -> {
                    if (authentication instanceof AppAuthentication app) {
                        audit.recordNow(AuditEvent.of("LOGOUT").actor(app.user().id()).ip(request.getRemoteAddr()));
                    }
                })
                .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
            .exceptionHandling(e -> e
                .authenticationEntryPoint((request, response, ex) ->
                    ApiExceptionHandler.write(response, 401, "UNAUTHENTICATED", "Du må logge inn."))
                .accessDeniedHandler((request, response, ex) ->
                    ApiExceptionHandler.write(response, 403, "FORBIDDEN", "Ikke tilgang.")))
            .addFilterBefore(new SessionPolicyFilter(sessions, audit), AuthorizationFilter.class)
            .addFilterAfter(new MaintenanceFilter(notices), SessionPolicyFilter.class);
        return http.build();
    }

    /** Økt-cookien: HttpOnly, Secure, SameSite=Strict. Ingen «husk meg»; varer til nettleseren lukkes eller økten utløper. */
    @Bean
    CookieSerializer cookieSerializer() {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName("regnskap_session");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(true);
        serializer.setSameSite("Strict");
        serializer.setCookiePath("/");
        return serializer;
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /**
     * PBKDF2-SHA256 med 600 000 iterasjoner (OWASP). Innebygd i JDK, ingen lengdegrense som bcrypt.
     * «pbkdf2» er den gamle innstillingen (310 000). Slike hasher byttes ut ved neste innlogging.
     */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new DelegatingPasswordEncoder("pbkdf2-600k", Map.of(
            "pbkdf2-600k", new Pbkdf2PasswordEncoder("", 16, 600_000,
                Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256),
            "pbkdf2", Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8()));
    }

    @Bean
    Webauthn4JRelyingPartyOperations webAuthnRelyingPartyOperations(
            PublicKeyCredentialUserEntityRepository entities, UserCredentialRepository credentials,
            @Value("${regnskap.security.webauthn.rp-id}") String rpId,
            @Value("${regnskap.security.webauthn.origins}") Set<String> origins) {
        var rp = PublicKeyCredentialRpEntity.builder().id(rpId).name("AE Regnskap").build();
        var operations = new Webauthn4JRelyingPartyOperations(entities, credentials, rp, origins);
        operations.setCustomizeRequestOptions(options -> options.userVerification(UserVerificationRequirement.REQUIRED));
        return operations;
    }

    @Bean
    PublicKeyCredentialUserEntityRepository publicKeyCredentialUserEntityRepository(JdbcTemplate jdbc, UserAccounts accounts) {
        // E-post og navn i nøkkelringen i stedet for bruker-id-en
        return new ReadableUserEntities(new JdbcPublicKeyCredentialUserEntityRepository(jdbc), accounts);
    }

    @Bean
    UserCredentialRepository userCredentialRepository(JdbcTemplate jdbc,
                                                      PublicKeyCredentialUserEntityRepository userEntities,
                                                      AuditLog audit, UserAccounts accounts, Mailer mailer,
                                                      AccountRecoveries recoveries) {
        AuditingUserCredentialRepository.Registration registration = (userId, store) -> {
            AppAuthentication auth = AuthSessions.current();
            if (auth == null || auth.stage() != AuthStage.RECOVERY) {
                store.run();
                return;
            }
            // Gjenoppretting: den nye passkeyen lagres i samme transaksjon som alt gammelt fjernes, eller ikke i det hele tatt
            if (!auth.user().id().equals(userId)) {
                throw new AccessDeniedException("Passkeyen tilhører en annen bruker");
            }
            var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            try {
                recoveries.complete(userId, request.getSession().getId(), "PASSKEY", AuthSessions.ip(request), store);
            } catch (ApiException e) {
                throw new AccessDeniedException(e.getMessage());
            }
        };
        return new AuditingUserCredentialRepository(new JdbcUserCredentialRepository(jdbc), userEntities, audit, registration, userId -> {
            // Ikke under første oppsett; da er det eieren selv som lager kontoen
            AppAuthentication auth = AuthSessions.current();
            if (userId != null && auth != null && auth.stage() == AuthStage.FULL) {
                accounts.findById(userId).ifPresent(user -> SecuritySettingsService.notify(mailer, user.email(), user.fullName(),
                    "En ny passkey er lagt til", "Det ble nettopp lagt til en ny passkey på kontoen din. Den kan brukes til å logge inn."));
            }
        });
    }

    /** Brukes bare av passkey-innloggingen for å slå opp brukeren (navnet er brukerens id). */
    @Bean
    UserDetailsService userDetailsService(UserAccounts accounts) {
        return username -> {
            UUID id;
            try {
                id = UUID.fromString(username);
            } catch (IllegalArgumentException e) {
                throw new UsernameNotFoundException("ukjent");
            }
            return accounts.findById(id)
                .map(u -> User.withUsername(username).password("").authorities("ROLE_" + u.role())
                    .disabled(!u.active()).build())
                .orElseThrow(() -> new UsernameNotFoundException("ukjent"));
        };
    }

    /** Aller først: avviser kodede adresser og for store forespørsler. */
    @Bean
    FilterRegistrationBean<RequestGuardFilter> requestGuardFilter() {
        var registration = new FilterRegistrationBean<>(new RequestGuardFilter());
        registration.setOrder(-102);
        return registration;
    }

    /** Frekvensbegrensning kjører før Spring Security (rekkefølge -100). */
    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilter(
            @Value("${regnskap.security.rate-limit.auth-per-minute:20}") int authPerMinute,
            @Value("${regnskap.security.rate-limit.registrations-per-hour:5}") int registrationsPerHour,
            RateLimitStatistics statistics) {
        var registration = new FilterRegistrationBean<>(new RateLimitFilter(authPerMinute, registrationsPerHour, statistics));
        registration.setOrder(-101);
        return registration;
    }

    @Bean
    DemoValue totpKeyDemoValue(@Value("${regnskap.security.totp-encryption-key:}") String key) {
        return new DemoValue("TOTP_ENCRYPTION_KEY", TotpCipher.isDemo(key),
            "Lag ekte nøkkel med «openssl rand -base64 32» og sett den i miljøet på serveren.");
    }

    @Bean
    DemoValue webAuthnDemoValue(@Value("${regnskap.security.webauthn.rp-id}") String rpId) {
        return new DemoValue("WEBAUTHN_RP_ID", "localhost".equals(rpId),
            "Sett til regnskap.example.com (og WEBAUTHN_ORIGINS til https://regnskap.example.com).");
    }
}
