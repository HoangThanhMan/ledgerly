package dev.ledgerly.ledger.internal.domain;

import dev.ledgerly.shared.Money;
import java.util.UUID;

/**
 * The state of an account that posting rules need: its current balance, the part of it held for payments that are
 * not decided yet, and whether it may go negative.
 */
public record Account(UUID id, Money balance, Money held, boolean allowNegative) {

    /** What the account may spend: its balance less what is held. */
    public Money available() {
        return balance.minus(held);
    }
}
