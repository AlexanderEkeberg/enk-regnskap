package no.aeregnskap.company;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

final class BrregEntityRegister implements EntityRegister {

    static final String BASE_URL = "https://data.brreg.no/enhetsregisteret/api";
    private final RestClient client;

    BrregEntityRegister(RestClient client) {
        this.client = client;
    }

    record Form(String kode) {
    }

    record Address(List<String> adresse, String postnummer, String poststed) {
    }

    record Unit(String organisasjonsnummer, String navn, Form organisasjonsform,
                Boolean registrertIMvaregisteret, Boolean registrertIForetaksregisteret, String slettedato,
                Address postadresse, Address forretningsadresse) {
    }

    @Override
    public Optional<Entry> lookup(String orgNumber) {
        try {
            Unit unit = client.get().uri("/enheter/{orgNumber}", orgNumber)
                .accept(MediaType.valueOf("application/vnd.brreg.enhetsregisteret.enhet.v2+json"))
                .retrieve().body(Unit.class);
            if (unit == null || !orgNumber.equals(unit.organisasjonsnummer())) {
                throw unavailable();
            }
            if (unit.slettedato() != null && !unit.slettedato().isBlank()) {
                return Optional.empty();
            }
            if (unit.navn() == null || unit.navn().isBlank() || unit.organisasjonsform() == null
                    || unit.organisasjonsform().kode() == null || unit.registrertIMvaregisteret() == null) {
                throw unavailable();
            }
            Address address = unit.postadresse() != null ? unit.postadresse() : unit.forretningsadresse();
            return Optional.of(new Entry(orgNumber, unit.navn(), unit.organisasjonsform().kode(),
                unit.registrertIMvaregisteret(), Boolean.TRUE.equals(unit.registrertIForetaksregisteret()),
                "Enhetsregisteret hos Brønnøysundregistrene", street(address),
                address == null ? null : address.postnummer(), address == null ? null : address.poststed()));
        } catch (HttpClientErrorException.NotFound ignored) {
            return Optional.empty();
        } catch (RestClientException ignored) {
            throw unavailable();
        }
    }

    private static String street(Address address) {
        if (address == null || address.adresse() == null) {
            return null;
        }
        String text = address.adresse().stream().filter(l -> l != null && !l.isBlank()).map(String::strip)
            .collect(Collectors.joining(", "));
        return text.isEmpty() ? null : text;
    }

    private static CompanyAccessException unavailable() {
        return new CompanyAccessException(HttpStatus.SERVICE_UNAVAILABLE, "REGISTER_UNAVAILABLE",
            "Enhetsregisteret er midlertidig utilgjengelig. Prøv igjen om litt.");
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "regnskap.company.register-mode", havingValue = "brreg")
    static class Setup {

        @Bean
        EntityRegister brregEntityRegister() {
            var transport = new SimpleClientHttpRequestFactory();
            transport.setConnectTimeout(Duration.ofSeconds(3));
            transport.setReadTimeout(Duration.ofSeconds(5));
            return new BrregEntityRegister(RestClient.builder().baseUrl(BASE_URL).requestFactory(transport).build());
        }
    }
}
