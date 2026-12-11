package dev.ledgerly.ledger;

import java.util.UUID;

/** Outcome of placing a hold. A rejected hold changed nothing. */
public sealed interface HoldResult {

    record Placed(UUID holdId) implements HoldResult {}

    /**
     * The hold was not placed: the account does not exist, is in another currency, or has less available than the
     * amount.
     */
    record Rejected(PostingResult.Rejected reason) implements HoldResult {}
}
