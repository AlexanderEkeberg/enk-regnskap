package no.aeregnskap.connections;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Foretakets egen Recommand-konto for EHF */
@RestController
@RequestMapping("/api/v1/connections/ehf")
class EhfConnectionController {

    private final EhfConnections connections;

    EhfConnectionController(EhfConnections connections) {
        this.connections = connections;
    }

    @GetMapping
    EhfConnections.View get() {
        return connections.get();
    }

    @PutMapping
    EhfConnections.View save(@RequestBody EhfConnections.Request request) {
        return connections.save(request);
    }

    @PostMapping("/remove")
    EhfConnections.View remove() {
        return connections.remove();
    }

    @PostMapping("/limit")
    EhfConnections.View limit(@RequestBody EhfConnections.LimitRequest request) {
        return connections.setLimit(request);
    }

    @Configuration(proxyBeanMethods = false)
    static class Beans {
        @Bean
        RecommandClient recommandClient(@Value("${regnskap.ehf.recommand.base-url:https://app.recommand.eu}") String baseUrl) {
            return new RecommandClient(baseUrl);
        }
    }
}
