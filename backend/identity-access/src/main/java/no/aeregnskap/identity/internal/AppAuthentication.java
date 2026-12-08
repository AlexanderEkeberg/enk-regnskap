package no.aeregnskap.identity.internal;

import java.util.List;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import no.aeregnskap.identity.CurrentUser;

/**
 * Innloggingen slik den lagres i økten. Rettighetene følger trinnet: bare {@link AuthStage#FULL}
 * gir {@code ROLE_USER}/{@code ROLE_OPERATOR}; de andre trinnene gir bare tilgang til neste steg.
 */
public final class AppAuthentication extends AbstractAuthenticationToken {

    private final CurrentUser user;
    private final AuthStage stage;

    AppAuthentication(CurrentUser user, AuthStage stage) {
        super(authorities(user, stage));
        this.user = user;
        this.stage = stage;
        setAuthenticated(true);
    }

    private static List<GrantedAuthority> authorities(CurrentUser user, AuthStage stage) {
        return switch (stage) {
            case SECOND_FACTOR -> List.of(new SimpleGrantedAuthority("STAGE_SECOND_FACTOR"));
            case SETUP -> List.of(new SimpleGrantedAuthority("STAGE_SETUP"));
            case RECOVERY -> List.of(new SimpleGrantedAuthority("STAGE_RECOVERY"));
            case FULL -> List.of(new SimpleGrantedAuthority("ROLE_" + user.role()));
        };
    }

    public CurrentUser user() {
        return user;
    }

    public AuthStage stage() {
        return stage;
    }

    @Override
    public Object getPrincipal() {
        return user;
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public String getName() {
        return user.id().toString();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AppAuthentication other && other.user.equals(user) && other.stage == stage;
    }

    @Override
    public int hashCode() {
        return user.hashCode() * 31 + stage.hashCode();
    }
}
