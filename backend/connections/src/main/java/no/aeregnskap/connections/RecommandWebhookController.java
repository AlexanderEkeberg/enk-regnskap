package no.aeregnskap.connections;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Hendelser fra Recommand (leveringsstatus). Uten innlogging; tokenet og HMAC-signaturen avgjør. */
@RestController
class RecommandWebhookController {

    private final EhfConnections connections;

    RecommandWebhookController(EhfConnections connections) {
        this.connections = connections;
    }

    @PostMapping(EhfConnections.WEBHOOK_PATH + "{token}")
    ResponseEntity<Void> receive(@PathVariable String token, @RequestBody(required = false) byte[] body,
                                 @RequestHeader(name = "X-Signature", required = false) String signature) {
        return ResponseEntity.status(connections.webhook(token, body, signature)).build();
    }
}
