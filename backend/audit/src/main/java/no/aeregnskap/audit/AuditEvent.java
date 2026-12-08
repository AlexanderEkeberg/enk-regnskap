package no.aeregnskap.audit;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * En hendelse i revisjonssporet.
 *
 * @param type        hendelsestype med store bokstaver, f.eks. {@code LOGIN_SUCCEEDED}
 * @param actorUserId hvem som gjorde det, eller {@code null}
 * @param companyId   hvilket foretak det gjelder, eller {@code null}
 * @param details     detaljer uten passord, koder, tokens eller regnskapstall
 * @param ipAddress   klientens IP-adresse, eller {@code null}
 */
public record AuditEvent(String type, UUID actorUserId, UUID companyId, Map<String, Object> details, String ipAddress) {

    public AuditEvent {
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    public static AuditEvent of(String type) {
        return new AuditEvent(type, null, null, Map.of(), null);
    }

    public AuditEvent actor(UUID userId) {
        return new AuditEvent(type, userId, companyId, details, ipAddress);
    }

    public AuditEvent company(UUID id) {
        return new AuditEvent(type, actorUserId, id, details, ipAddress);
    }

    public AuditEvent ip(String ip) {
        return new AuditEvent(type, actorUserId, companyId, details, ip);
    }

    public AuditEvent detail(String key, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(details);
        copy.put(key, value);
        return new AuditEvent(type, actorUserId, companyId, copy, ipAddress);
    }
}
