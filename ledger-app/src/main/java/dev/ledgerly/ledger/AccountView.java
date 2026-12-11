package dev.ledgerly.ledger;

import dev.ledgerly.shared.Money;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An account and its current balance.
 *
 * @param held the part of the balance set aside by holds that are still active. It may not be spent.
 * @param ownerId the user the account belongs to. Null for system accounts, and for wallets opened before accounts
 *     had owners.
 */
public record AccountView(
        UUID id,
        AccountType type,
        Money balance,
        Money held,
        @Nullable UUID ownerId,
        Instant createdAt) {

    /** What the account may spend: its balance less what is held. */
    public Money available() {
        return balance.minus(held);
    }
}
