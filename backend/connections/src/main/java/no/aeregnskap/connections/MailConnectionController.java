package no.aeregnskap.connections;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Foretakets e-posttilkobling. Foretaket hentes alltid fra innlogget bruker. */
@RestController
@RequestMapping("/api/v1/connections/mail")
class MailConnectionController {

    private final MailConnections connections;

    MailConnectionController(MailConnections connections) {
        this.connections = connections;
    }

    @GetMapping
    MailConnections.View get() {
        return connections.get();
    }

    @PutMapping
    MailConnections.View save(@RequestBody MailConnections.Request request) {
        return connections.save(request);
    }

    @PostMapping("/remove")
    MailConnections.View remove() {
        return connections.remove();
    }

    @PostMapping("/fetch")
    MailConnections.FetchSummary fetch() {
        return connections.fetchNow();
    }

    @Configuration(proxyBeanMethods = false)
    static class Beans {
        @Bean
        MailClient mailClient() {
            return new MailClient();
        }
    }
}
