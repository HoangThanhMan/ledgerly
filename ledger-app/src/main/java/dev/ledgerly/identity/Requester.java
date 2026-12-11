package dev.ledgerly.identity;

import java.util.Set;
import java.util.UUID;

/**
 * Who a request is made by, for the endpoints that also take a merchant's API key. A handler gets it by declaring a
 * parameter of this type. Every other endpoint takes a {@link Caller}: a user.
 */
public sealed interface Requester {

    /** A signed-in user, as their access token says. */
    record User(Caller caller) implements Requester {}

    /** A merchant's server, authenticated by one of the merchant's API keys. */
    record MerchantKey(UUID merchantId, UUID keyId, Set<String> scopes) implements Requester {

        public MerchantKey {
            scopes = Set.copyOf(scopes);
        }

        public boolean allows(String scope) {
            return scopes.contains(scope);
        }
    }
}
