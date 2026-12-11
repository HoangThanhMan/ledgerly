package dev.ledgerly.ledger.internal.application;

import dev.ledgerly.ledger.AccountView;
import dev.ledgerly.ledger.CaptureResult;
import dev.ledgerly.ledger.EntryView;
import dev.ledgerly.ledger.HoldResult;
import dev.ledgerly.ledger.LedgerApi;
import dev.ledgerly.ledger.Posting;
import dev.ledgerly.ledger.PostingRequest;
import dev.ledgerly.ledger.PostingResult;
import dev.ledgerly.ledger.SystemAccount;
import dev.ledgerly.ledger.TransactionView;
import dev.ledgerly.ledger.internal.domain.Account;
import dev.ledgerly.ledger.internal.domain.EntryDraft;
import dev.ledgerly.ledger.internal.domain.PostingDecision;
import dev.ledgerly.ledger.internal.domain.PostingRules;
import dev.ledgerly.ledger.internal.persistence.AccountRepository;
import dev.ledgerly.ledger.internal.persistence.EntryRepository;
import dev.ledgerly.ledger.internal.persistence.HoldRepository;
import dev.ledgerly.ledger.internal.persistence.HoldRepository.HoldRow;
import dev.ledgerly.ledger.internal.persistence.TransactionRepository;
import dev.ledgerly.ledger.internal.persistence.TransactionRepository.TransactionRow;
import dev.ledgerly.shared.Money;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class LedgerService implements LedgerApi {

    private final AccountRepository accounts;
    private final TransactionRepository transactions;
    private final EntryRepository entries;
    private final HoldRepository holds;

    private final Duration lockTimeout;
    private final MeterRegistry meters;
    private final Timer lockWait;

    LedgerService(
            AccountRepository accounts,
            TransactionRepository transactions,
            EntryRepository entries,
            HoldRepository holds,
            @Value("${ledgerly.ledger.lock-timeout:2s}") Duration lockTimeout,
            MeterRegistry meters) {
        this.accounts = accounts;
        this.transactions = transactions;
        this.entries = entries;
        this.holds = holds;
        this.lockTimeout = lockTimeout;
        this.meters = meters;
        this.lockWait = Timer.builder("ledgerly.posting.lock.wait")
                .description("Time a posting waits for the row locks on its accounts")
                .register(meters);
    }

    @Override
    @Transactional
    public AccountView openAccount(Currency currency, UUID ownerId) {
        return accounts.insertUserWallet(currency, ownerId);
    }

    @Override
    @Transactional
    public AccountView openMerchantPayoutAccount(Currency currency) {
        return accounts.insertMerchantPayout(currency);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AccountView> accountsOwnedBy(UUID ownerId) {
        return accounts.findOwnedBy(ownerId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AccountView> findAccount(UUID accountId) {
        return accounts.findView(accountId);
    }

    @Override
    @Transactional
    public UUID clearingAccount(UUID merchantId, Currency currency) {
        // One clearing account per merchant for now. Sharding it, to spread a busy merchant's captures over several
        // rows, would add a shard number here.
        return accounts.findOrInsertClearing("clearing:" + merchantId + ":0", currency);
    }

    @Override
    @Transactional(readOnly = true)
    public UUID systemAccountId(SystemAccount account) {
        return accounts.findIdByCode(account.code())
                .orElseThrow(() -> new IllegalStateException("system account " + account.code() + " is not seeded"));
    }

    @Override
    @Transactional
    public PostingResult post(PostingRequest request) {
        List<UUID> ids = request.postings().stream().map(Posting::accountId).toList();
        return switch (PostingRules.apply(lock(ids), request.postings())) {
            case PostingDecision.Rejected rejected -> rejected.reason();
            case PostingDecision.Accepted accepted -> write(request, accepted.entries());
        };
    }

    private List<Account> lock(List<UUID> accountIds) {
        Timer.Sample wait = Timer.start(meters);
        try {
            return accounts.lockAll(accountIds, lockTimeout);
        } finally {
            wait.stop(lockWait);
        }
    }

    private PostingResult.Posted write(PostingRequest request, List<EntryDraft> drafts) {
        TransactionRow transaction = transactions.insert(request.type(), request.reference());
        entries.insertAll(transaction.id(), drafts);
        for (EntryDraft draft : drafts) {
            accounts.updateBalance(draft.accountId(), draft.balanceAfter().amount());
        }
        return new PostingResult.Posted(transaction.id(), transaction.createdAt());
    }

    @Override
    @Transactional(readOnly = true)
    public List<EntryView> history(UUID accountId, @Nullable Long olderThan, int limit) {
        return entries.findByAccountOlderThan(accountId, olderThan == null ? Long.MAX_VALUE : olderThan, limit);
    }

    @Override
    @Transactional
    public HoldResult placeHold(UUID accountId, Money amount, UUID reference) {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("a hold needs a positive amount, got " + amount);
        }
        List<Account> locked = lock(List.of(accountId));
        if (locked.isEmpty()) {
            return new HoldResult.Rejected(new PostingResult.AccountNotFound(accountId));
        }
        Account account = locked.getFirst();
        if (!account.balance().currency().equals(amount.currency())) {
            return new HoldResult.Rejected(new PostingResult.CurrencyMismatch(
                    accountId, account.balance().currency(), amount.currency()));
        }
        if (!account.allowNegative() && account.available().isLessThan(amount)) {
            return new HoldResult.Rejected(new PostingResult.InsufficientFunds(accountId, account.available(), amount));
        }
        accounts.addHeld(accountId, amount.amount());
        return new HoldResult.Placed(holds.insert(accountId, reference, amount.amount()));
    }

    @Override
    @Transactional
    public boolean releaseHold(UUID reference) {
        HoldRow hold = existingHold(reference);
        if (hold.status() != HoldRepository.Status.ACTIVE) {
            return false;
        }
        // The account first, as every posting does: a capture of the same hold then waits here, not on the hold.
        lock(List.of(hold.accountId()));
        if (!holds.close(reference, HoldRepository.Status.RELEASED)) {
            return false;
        }
        accounts.addHeld(hold.accountId(), -hold.amount());
        return true;
    }

    @Override
    @Transactional
    public CaptureResult captureHold(UUID reference, PostingRequest request) {
        HoldRow hold = existingHold(reference);
        boolean debitsTheHold = request.postings().stream()
                .anyMatch(posting -> posting.accountId().equals(hold.accountId())
                        && posting.amount().amount() == -hold.amount());
        if (!debitsTheHold) {
            throw new IllegalArgumentException(
                    "capturing hold " + reference + " must take " + hold.amount() + " out of " + hold.accountId());
        }
        if (hold.status() != HoldRepository.Status.ACTIVE) {
            return new CaptureResult.HoldNotActive(reference);
        }

        List<UUID> ids = request.postings().stream().map(Posting::accountId).toList();
        // Decide on the balances as they will be once the hold is freed, but write nothing before the hold is
        // closed: a release that won the race leaves this capture without effect.
        List<Account> freed = lock(ids).stream()
                .map(account -> account.id().equals(hold.accountId())
                        ? new Account(
                                account.id(),
                                account.balance(),
                                account.held()
                                        .minus(Money.of(
                                                hold.amount(), account.held().currency())),
                                account.allowNegative())
                        : account)
                .toList();
        PostingDecision decision = PostingRules.apply(freed, request.postings());
        if (decision instanceof PostingDecision.Rejected rejected) {
            return new CaptureResult.Rejected(rejected.reason());
        }
        if (!holds.close(reference, HoldRepository.Status.CAPTURED)) {
            return new CaptureResult.HoldNotActive(reference);
        }
        accounts.addHeld(hold.accountId(), -hold.amount());
        PostingResult.Posted posted = write(request, ((PostingDecision.Accepted) decision).entries());
        return new CaptureResult.Captured(posted.transactionId(), posted.createdAt());
    }

    private HoldRow existingHold(UUID reference) {
        return holds.findByReference(reference)
                .orElseThrow(() -> new IllegalArgumentException("there is no hold for " + reference));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TransactionView> findTransaction(UUID transactionId) {
        return transactions
                .find(transactionId)
                .map(row -> new TransactionView(
                        row.id(), row.type(), row.reference(), row.createdAt(), entries.findByTransaction(row.id())));
    }
}
