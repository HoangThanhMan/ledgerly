package dev.ledgerly.ledger;

import dev.ledgerly.shared.Money;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Entry point of the ledger module. Other modules use only this interface and the types next to it. */
public interface LedgerApi {

    /** Opens an empty user wallet that belongs to the given user. */
    AccountView openAccount(Currency currency, UUID ownerId);

    /** Opens the empty account a new merchant is paid out from. */
    AccountView openMerchantPayoutAccount(Currency currency);

    /** The user wallets of a user, oldest first. */
    List<AccountView> accountsOwnedBy(UUID ownerId);

    Optional<AccountView> findAccount(UUID accountId);

    /**
     * The clearing account of the merchant, where its captured payments collect until they are settled. Opened the
     * first time it is asked for.
     */
    UUID clearingAccount(UUID merchantId, Currency currency);

    UUID systemAccountId(SystemAccount account);

    /**
     * Writes a balanced transaction atomically: one entry per posting and the new balances.
     *
     * @throws IllegalArgumentException if the postings are malformed (fewer than two, a zero amount, the same account
     *     twice, or a non-zero sum)
     */
    PostingResult post(PostingRequest request);

    /**
     * Entries of an account, newest first.
     *
     * @param olderThan id of the last entry of the previous page, or {@code null} for the first page
     */
    List<EntryView> history(UUID accountId, @Nullable Long olderThan, int limit);

    /**
     * Sets {@code amount} aside in the account for the business object {@code reference}: the balance stays, but the
     * money may no longer be spent. Writes no entries.
     *
     * @throws IllegalArgumentException if the amount is not positive
     * @throws org.springframework.dao.DuplicateKeyException if a hold for this reference already exists
     */
    HoldResult placeHold(UUID accountId, Money amount, UUID reference);

    /**
     * Gives the money of the active hold for {@code reference} back to its account.
     *
     * @return whether this call released it: false if the hold was already captured or released
     * @throws IllegalArgumentException if there is no hold for this reference
     */
    boolean releaseHold(UUID reference);

    /**
     * Closes the active hold for {@code reference} and posts {@code request} in the same database transaction. The
     * held amount is freed first, so the postings may spend it. They must take exactly the held amount out of the
     * held account.
     *
     * @throws IllegalArgumentException if there is no hold for this reference, or the postings do not debit the held
     *     account by the held amount
     */
    CaptureResult captureHold(UUID reference, PostingRequest request);

    Optional<TransactionView> findTransaction(UUID transactionId);
}
