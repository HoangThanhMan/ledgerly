package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.internal.application.ApiKeyService.KeyHolder;
import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** A request authenticated by a merchant's API key. It acts for that merchant and has no user. */
final class ApiKeyAuthentication extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    /** The authority every API key request has, to tell it from a user's request. */
    static final String AUTHORITY = "API_KEY";

    private final transient KeyHolder holder;

    ApiKeyAuthentication(KeyHolder holder) {
        super(List.of(new SimpleGrantedAuthority(AUTHORITY)));
        this.holder = holder;
        setAuthenticated(true);
    }

    KeyHolder holder() {
        return holder;
    }

    /** The key's secret is never kept once the request is authenticated. */
    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return holder.keyId();
    }
}
