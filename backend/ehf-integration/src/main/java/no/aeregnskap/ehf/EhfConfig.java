package no.aeregnskap.ehf;

import java.util.Arrays;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import no.aeregnskap.platform.DemoValue;

/** Velger EHF-transport med {@code regnskap.ehf.transport}: {@code demo} (standard) eller {@code manual}. */
@Configuration(proxyBeanMethods = false)
class EhfConfig {

    @Bean
    EInvoiceTransport eInvoiceTransport(@Value("${regnskap.ehf.transport:demo}") String transport,
                                        @Value("${regnskap.ehf.demo.unknown-recipients:}") String unknown) {
        return switch (transport) {
            case "demo" -> new DemoRecommandTransport(Arrays.stream(unknown.split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.toSet()));
            case "manual" -> new ManualPortalTransport();
            default -> throw new IllegalStateException("Ukjent EHF-transport: " + transport + " (bruk demo eller manual)");
        };
    }

    @Bean
    DemoValue ehfTransportDemoValue(EInvoiceTransport transport) {
        return new DemoValue("EHF_TRANSPORT", transport instanceof DemoRecommandTransport,
            "Opprett konto hos Recommand, legg API-nøkkelen i miljøet og ta i bruk RecommandTransport. "
                + "Til da kan regnskap.ehf.transport=manual brukes (EHF-filen lastes opp manuelt).");
    }

}
