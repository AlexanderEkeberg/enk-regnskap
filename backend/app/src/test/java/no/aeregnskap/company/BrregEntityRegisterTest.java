package no.aeregnskap.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import no.aeregnskap.platform.DemoValue;

class BrregEntityRegisterTest {

    private static final String NUMBER = "999000029";
    private static final String TARGET = BrregEntityRegister.BASE_URL + "/enheter/" + NUMBER;
    private final RestClient.Builder builder = RestClient.builder().baseUrl(BrregEntityRegister.BASE_URL);
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final BrregEntityRegister register = new BrregEntityRegister(builder.build());

    @Test
    void valgAvRegisterAktivererRiktigKlient() {
        var contexts = new ApplicationContextRunner()
            .withUserConfiguration(DemoEntityRegister.class, BrregEntityRegister.Setup.class);
        contexts.run(ctx -> {
            assertThat(ctx).hasSingleBean(EntityRegister.class);
            assertThat(ctx).hasSingleBean(DemoValue.class);
        });
        contexts.withPropertyValues("regnskap.company.register-mode=brreg").run(ctx -> {
            assertThat(ctx).hasSingleBean(EntityRegister.class);
            assertThat(ctx.getBean(EntityRegister.class)).isInstanceOf(BrregEntityRegister.class);
            assertThat(ctx).doesNotHaveBean(DemoValue.class);
        });
    }

    @Test
    void leserOffentligeEnhetsfelter() {
        server.expect(requestTo(TARGET)).andRespond(withSuccess("""
            {"organisasjonsnummer":"999000029","navn":"Eksempel ENK",
             "organisasjonsform":{"kode":"ENK"},"registrertIMvaregisteret":true,
             "forretningsadresse":{"adresse":["Storgata 1"],"postnummer":"1440","poststed":"DRØBAK"},
             "postadresse":{"adresse":["c/o Ola","Postboks 5"],"postnummer":"1441","poststed":"DRØBAK"}}
            """, MediaType.valueOf("application/vnd.brreg.enhetsregisteret.enhet.v2+json")));
        assertThat(register.lookup(NUMBER)).hasValueSatisfying(entry -> {
            assertThat(entry.orgNumber()).isEqualTo(NUMBER);
            assertThat(entry.legalForm()).isEqualTo("ENK");
            assertThat(entry.vatRegistered()).isTrue();
            assertThat(entry.addressLine()).isEqualTo("c/o Ola, Postboks 5");
            assertThat(entry.postalCode()).isEqualTo("1441");
            assertThat(entry.city()).isEqualTo("DRØBAK");
            assertThat(entry.source()).contains("Brønnøysundregistrene");
        });
        server.verify();
    }

    @Test
    void skillerMellomManglendeEnhetOgRegisterfeil() {
        server.expect(requestTo(TARGET)).andRespond(withResourceNotFound());
        server.expect(requestTo(TARGET)).andRespond(withServerError());
        assertThat(register.lookup(NUMBER)).isEmpty();
        assertThatThrownBy(() -> register.lookup(NUMBER)).isInstanceOfSatisfying(CompanyAccessException.class,
            e -> assertThat(e.code).isEqualTo("REGISTER_UNAVAILABLE"));
        server.verify();
    }

    @Test
    void avviserUfullstendigeEllerFeilRegisteropplysninger() {
        server.expect(requestTo(TARGET))
            .andRespond(withSuccess("{\"organisasjonsnummer\":\"999000029\",\"navn\":\"Eksempel ENK\"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> register.lookup(NUMBER)).isInstanceOfSatisfying(CompanyAccessException.class,
            e -> assertThat(e.code).isEqualTo("REGISTER_UNAVAILABLE"));
        server.verify();
    }
}
