package no.aeregnskap.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


import org.junit.jupiter.api.Test;

class MailServersTest {

    @Test
    void egneServereMåVæreOffentligeOgKrypterte() {
        assertThatThrownBy(() -> MailServers.checkOther("imap.example.com", 143, "smtp.example.com", 465, false, true))
            .hasMessageContaining("993");
        assertThatThrownBy(() -> MailServers.checkOther("imap.example.com", 993, "smtp.example.com", 25, false, true))
            .hasMessageContaining("465");
        assertThatThrownBy(() -> MailServers.checkOther("imap.example.com", 993, "smtp.example.com", 465, false, false))
            .hasMessageContaining("kryptert");
        assertThatThrownBy(() -> MailServers.checkOther("127.0.0.1", 993, "smtp.example.com", 465, false, true))
            .hasMessageContaining("offentlig");
        assertThatThrownBy(() -> MailServers.requirePublic("localhost")).hasMessageContaining("offentlig");
        assertThatThrownBy(() -> MailServers.requirePublic("10.0.0.5")).hasMessageContaining("offentlig");
        assertThatThrownBy(() -> MailServers.requirePublic("192.168.1.1")).hasMessageContaining("offentlig");
        assertThatThrownBy(() -> MailServers.checkOther("imap.example.com:8080/x", 993, "smtp.example.com", 465, false, true))
            .hasMessageContaining("IMAP-serveren");
    }

    @Test
    void kjenteLeverandørerHarFasteServere() {
        assertThat(MailServers.known(MailServers.Provider.ONE_COM, "post@firma.no").imapHost()).isEqualTo("imap.one.com");
        assertThat(MailServers.known(MailServers.Provider.GMAIL, "a@gmail.com").smtpHost()).isEqualTo("smtp.gmail.com");
        assertThat(MailServers.known(MailServers.Provider.ZOHO_EU, "post@firma.no").imapHost()).isEqualTo("imappro.zoho.eu");
        assertThat(MailServers.known(MailServers.Provider.ZOHO_EU, "ola@zohomail.eu").imapHost()).isEqualTo("imap.zoho.eu");
    }
}
