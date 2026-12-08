package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

class SupplierTest extends BusinessTestSupport {

    private static final String URL = "/api/v1/suppliers";

    @Test
    void leverandorerHarForetaksskilleVersjonOgArkiv() throws java.sql.SQLException {
        var api = approvedOwner().api();
        var other = approvedOwner().api();
        var lookup = api.post(URL + "/lookup", Map.of("orgNumber", "999 000 053"));
        assertThat(lookup.status()).isEqualTo(200);
        assertThat(lookup.json().get("name").asString()).isEqualTo("Eksempel AS");
        assertThat(lookup.json().get("legalForm").asString()).isEqualTo("AS");

        var request = Map.of("name", "Leverandør A", "orgNumber", "999 000 029");
        var supplier = api.post(URL, request);
        assertThat(supplier.status()).isEqualTo(201);
        assertThat(supplier.json().get("orgNumber").asString()).isEqualTo("999000029");
        var id = URL + "/" + supplier.json().get("id").asString();
        assertThat(other.get(id).status()).isEqualTo(404);
        assertThat(other.post(URL, request).status()).isEqualTo(201);
        assertThat(api.post(URL, request).code()).isEqualTo("SUPPLIER_EXISTS");
        var edit = Map.of("name", "Leverandør B", "orgNumber", "999000029", "version", 0);
        assertThat(api.put(id, edit).status()).isEqualTo(200);
        assertThat(api.put(id, edit).code()).isEqualTo("STALE_VERSION");
        assertThat(api.post(id + "/archive").status()).isEqualTo(200);
        assertThat(api.get(id).json().get("archived").asBoolean()).isTrue();
        assertThat(api.get(URL).json().size()).isZero();
        assertThat(api.get(URL + "?archived=true").json().size()).isEqualTo(1);

        assertThat(other.post(id + "/restore").status()).isEqualTo(404);
        assertThat(api.post(id + "/restore").json().get("archived").asBoolean()).isFalse();
        assertThat(api.get(URL).json().size()).isEqualTo(1);
        // Et nytt aktivt foretak med samme org.nr. hindrer at det gamle hentes tilbake
        api.post(id + "/archive");
        assertThat(api.post(URL, request).status()).isEqualTo(201);
        assertThat(api.post(id + "/restore").code()).isEqualTo("SUPPLIER_EXISTS");
    }

    @Test
    void kontonummerOgVanligKostnadKontrolleres() throws java.sql.SQLException {
        var api = approvedOwner().api();
        assertThat(api.post(URL, Map.of("name", "A", "bankAccount", "1234.56.78901")).code()).isEqualTo("INVALID_BANK_ACCOUNT");
        assertThat(api.post(URL, Map.of("name", "A", "costAccount", "1920")).code()).isEqualTo("INVALID_EXPENSE_ACCOUNT");
        var ok = api.post(URL, Map.of("name", "A", "bankAccount", "1234.56.78903", "costAccount", "6900"));
        assertThat(ok.status()).isEqualTo(201);
        assertThat(ok.json().get("bankAccount").asString()).isEqualTo("12345678903");
        assertThat(ok.json().get("costAccount").asString()).isEqualTo("6900");
    }
}
