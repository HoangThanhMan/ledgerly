package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.CurrentRequester;
import dev.ledgerly.identity.Requester;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** The requester of the current request, as authentication left it in the security context. */
@Component
class SecurityContextRequester implements CurrentRequester {

    @Override
    public Optional<Requester> get() {
        return RequesterArgumentResolver.requesterOf(
                SecurityContextHolder.getContext().getAuthentication());
    }
}
