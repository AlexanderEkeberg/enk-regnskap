package no.aeregnskap.identity.internal;

final class MonitoringAuthorization {

    private MonitoringAuthorization() {
    }

    static boolean matches(String token, String authorization) {
        return token.length() >= 32 && authorization != null && authorization.startsWith("Bearer ")
            && Crypto.constantTimeEquals(token, authorization.substring(7));
    }
}
