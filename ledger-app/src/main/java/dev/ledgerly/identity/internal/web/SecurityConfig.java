package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.Role;
import dev.ledgerly.identity.internal.application.ApiKeyService;
import dev.ledgerly.identity.internal.application.JwtIssuer;
import dev.ledgerly.identity.internal.application.JwtKeys;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * Who may call what. Requests carry a JWT issued by {@code /v1/auth/login}: there are no sessions and no cookies, so
 * there is nothing for CSRF to forge.
 *
 * <p>Signing up and in, the root address (a redirect to the API document), the API document and the actuator
 * endpoints the application exposes are open. Every other request needs a valid token. What a signed-in user may do
 * with a particular wallet or merchant is decided by the module that owns it, not here.
 *
 * <p>A merchant's server authenticates with {@code Authorization: ApiKey <key>} instead. Such a request has no user,
 * so it reaches only the endpoints meant for keys; anywhere else it is refused with 403.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    @Bean
    SecurityFilterChain api(
            HttpSecurity http,
            ProblemAuthenticationEntryPoint unauthenticated,
            ProblemAccessDeniedHandler forbidden,
            ApiKeyService apiKeys)
            throws Exception {
        AuthorizationManager<RequestAuthorizationContext> user = AuthorizationManagers.allOf(
                AuthenticatedAuthorizationManager.authenticated(), SecurityConfig::notAnApiKey);
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(
                        new ApiKeyAuthenticationFilter(apiKeys, unauthenticated), BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(requests -> requests.requestMatchers(HttpMethod.POST, "/v1/auth/switch-merchant")
                        .access(user)
                        .requestMatchers(HttpMethod.POST, "/v1/auth/**")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/")
                        .permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/metrics/**")
                        .permitAll()
                        .requestMatchers(
                                "/v3/api-docs",
                                "/v3/api-docs/**",
                                "/v3/api-docs.yaml",
                                "/swagger-ui/**",
                                "/swagger-ui.html")
                        .permitAll()
                        // The endpoints for merchants' servers: an API key, or a token that acts for the merchant.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/v1/merchants/current",
                                "/v1/payments",
                                "/v1/payments/*",
                                "/v1/payments/*/refunds")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, "/v1/payments/*/refunds")
                        .authenticated()
                        .anyRequest()
                        .access(user))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .authenticationEntryPoint(unauthenticated)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(roleFromClaim())))
                .exceptionHandling(exceptions ->
                        exceptions.authenticationEntryPoint(unauthenticated).accessDeniedHandler(forbidden))
                .build();
    }

    /**
     * Besides signature and expiry, the token must name a role that still exists. A token issued under a role that
     * has since been retired is refused like any invalid token, rather than failing the request it is sent with.
     */
    @Bean
    JwtDecoder jwtDecoder(@Value("${ledgerly.security.jwt.secret}") String secret) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(JwtKeys.secretKey(secret))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefault(),
                new JwtClaimValidator<String>(JwtIssuer.ROLE_CLAIM, SecurityConfig::isKnownRole),
                SecurityConfig::merchantClaimsAreWellFormed));
        return decoder;
    }

    private static AuthorizationResult notAnApiKey(
            Supplier<? extends @Nullable Authentication> authentication, RequestAuthorizationContext request) {
        return new AuthorizationDecision(!(authentication.get() instanceof ApiKeyAuthentication));
    }

    /** A token acts for a merchant with both its id and the role in it, or with neither. */
    private static OAuth2TokenValidatorResult merchantClaimsAreWellFormed(Jwt jwt) {
        String merchant = jwt.getClaimAsString(JwtIssuer.MERCHANT_CLAIM);
        String role = jwt.getClaimAsString(JwtIssuer.MEMBER_ROLE_CLAIM);
        boolean wellFormed = (merchant == null && role == null)
                || (merchant != null
                        && role != null
                        && isUuid(merchant)
                        && Arrays.stream(MemberRole.values())
                                .anyMatch(known -> known.name().equals(role)));
        return wellFormed
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "malformed merchant claims", null));
    }

    private static boolean isUuid(String value) {
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isKnownRole(@Nullable String role) {
        return role != null
                && Arrays.stream(Role.values()).anyMatch(known -> known.name().equals(role));
    }

    /** The {@code role} claim becomes the authority {@code ROLE_<role>}. */
    private static JwtAuthenticationConverter roleFromClaim() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(JwtIssuer.ROLE_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }
}
