package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.Requester;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** Fills a handler parameter of type {@link Requester} from an access token or a merchant's API key. */
class RequesterArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType().equals(Requester.class);
    }

    @Override
    public Requester resolveArgument(
            MethodParameter parameter,
            @Nullable ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            @Nullable WebDataBinderFactory binderFactory) {
        return requesterOf(SecurityContextHolder.getContext().getAuthentication())
                // Only reachable if a handler that needs a requester is left open in SecurityConfig.
                .orElseThrow(() -> new IllegalStateException(parameter.getExecutable()
                        + " needs an authenticated request, but it has neither token nor key"));
    }

    /** The requester an authentication stands for: empty unless it is an access token or an API key. */
    static Optional<Requester> requesterOf(@Nullable Authentication authentication) {
        return switch (authentication) {
            case ApiKeyAuthentication key ->
                Optional.of(new Requester.MerchantKey(
                        key.holder().merchantId(),
                        key.holder().keyId(),
                        Set.copyOf(key.holder().scopes())));
            case JwtAuthenticationToken token ->
                Optional.of(new Requester.User(CallerArgumentResolver.callerOf(token)));
            case null, default -> Optional.empty();
        };
    }
}
