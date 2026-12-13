package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.internal.application.ApiKeyService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates requests that carry {@code Authorization: ApiKey <key>}. A key that is unknown, wrong or revoked ends
 * the request with the same 401 as a bad access token. Requests with any other header are left to the next filter.
 */
class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final String SCHEME = "ApiKey ";

    private final ApiKeyService keys;
    private final AuthenticationEntryPoint unauthenticated;

    ApiKeyAuthenticationFilter(ApiKeyService keys, AuthenticationEntryPoint unauthenticated) {
        this.keys = keys;
        this.unauthenticated = unauthenticated;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
            chain.doFilter(request, response);
            return;
        }
        var holder = keys.authenticate(header.substring(SCHEME.length()).strip());
        if (holder.isEmpty()) {
            SecurityContextHolder.clearContext();
            unauthenticated.commence(request, response, new BadCredentialsException("invalid API key"));
            return;
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new ApiKeyAuthentication(holder.get()));
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }
}
