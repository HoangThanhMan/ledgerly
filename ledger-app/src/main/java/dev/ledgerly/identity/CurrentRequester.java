package dev.ledgerly.identity;

import java.util.Optional;

/**
 * Who the request being handled is made by, for code that runs before any handler, such as a servlet filter placed
 * after authentication. Handlers declare a {@link Requester} or {@link Caller} parameter instead.
 */
public interface CurrentRequester {

    /** The requester, or empty if the request is not authenticated (or not by a token or an API key). */
    Optional<Requester> get();
}
