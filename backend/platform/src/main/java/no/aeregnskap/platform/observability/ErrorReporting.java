package no.aeregnskap.platform.observability;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

import no.aeregnskap.platform.DemoValue;

/** Velger mottaker for feilrapporter: e-post når {@code ERROR_REPORT_EMAIL} er satt, ellers bare minnet (lokalt). */
@Configuration(proxyBeanMethods = false)
class ErrorReporting {

    @Bean
    ErrorReporter errorReporter(JavaMailSender sender, Clock clock, @Value("${regnskap.mail.from}") String from,
                                @Value("${regnskap.monitoring.error-email:}") String to) {
        return to.isBlank() ? new DemoErrorReporter() : new EmailErrorReporter(sender, clock, from, to.strip());
    }

    @Bean
    DemoValue errorReportDemoValue(@Value("${regnskap.monitoring.error-email:}") String to) {
        return new DemoValue("ERROR_REPORTER", to.isBlank(), "Sett ERROR_REPORT_EMAIL til adressen som skal få varsel om feil.");
    }
}
