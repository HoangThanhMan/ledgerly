package dev.ledgerly.identity;

import java.util.Optional;
import java.util.UUID;

/** What other modules may know about merchants. */
public interface Merchants {

    /** The plans a merchant can be on. */
    enum Plan {
        FREE,
        PRO
    }

    /** A merchant as other modules see it. */
    record Merchant(UUID id, String name, Plan plan) {}

    Optional<Merchant> find(UUID merchantId);
}
