package dev.ledgerly.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.TestUsers;
import dev.ledgerly.ledger.PostingResult.AccountNotFound;
import dev.ledgerly.ledger.PostingResult.InsufficientFunds;
import dev.ledgerly.ledger.PostingResult.Posted;
import dev.ledgerly.shared.Money;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Holds set money aside without moving it, then either give it back or let a posting spend it, exactly once. */
class LedgerHoldsIT extends AbstractIntegrationTest {

    private static final Currency VND = Currency.getInstance("VND");

    private final LedgerApi ledger;
    private final JdbcClient jdbc;
    private final InvariantChecker invariants;
    private final UUID owner;

    LedgerHoldsIT(@Autowired LedgerApi ledger, @Autowired JdbcClient jdbc) {
        this.ledger = ledger;
        this.jdbc = jdbc;
        this.invariants = new InvariantChecker(jdbc);
        this.owner = TestUsers.create(jdbc);
    }

    @Test
    void placedHoldLowersWhatIsAvailableButNotTheBalance() {
        UUID wallet = fundedWallet(1_000);

        HoldResult result = ledger.placeHold(wallet, vnd(400), UUID.randomUUID());

        assertThat(result).isInstanceOf(HoldResult.Placed.class);
        AccountView account = ledger.findAccount(wallet).orElseThrow();
        assertThat(account.balance()).isEqualTo(vnd(1_000));
        assertThat(account.held()).isEqualTo(vnd(400));
        assertThat(account.available()).isEqualTo(vnd(600));
        assertThat(ledger.history(wallet, null, 10)).hasSize(1);
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void holdForMoreThanIsAvailableIsRejectedAndChangesNothing() {
        UUID wallet = fundedWallet(1_000);
        ledger.placeHold(wallet, vnd(700), UUID.randomUUID());

        HoldResult result = ledger.placeHold(wallet, vnd(301), UUID.randomUUID());

        assertThat(result).isEqualTo(new HoldResult.Rejected(new InsufficientFunds(wallet, vnd(300), vnd(301))));
        assertThat(heldBy(wallet)).isEqualTo(vnd(700));
    }

    @Test
    void holdOnAnUnknownAccountIsRejected() {
        UUID unknown = UUID.randomUUID();

        assertThat(ledger.placeHold(unknown, vnd(1), UUID.randomUUID()))
                .isEqualTo(new HoldResult.Rejected(new AccountNotFound(unknown)));
    }

    @Test
    void secondHoldForTheSameReferenceIsRefused() {
        UUID wallet = fundedWallet(1_000);
        UUID reference = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(100), reference);

        assertThatThrownBy(() -> ledger.placeHold(wallet, vnd(100), reference))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(heldBy(wallet)).isEqualTo(vnd(100));
    }

    @Test
    void transferThatWouldSpendHeldMoneyIsRejected() {
        UUID wallet = fundedWallet(1_000);
        UUID other = ledger.openAccount(VND, owner).id();
        ledger.placeHold(wallet, vnd(400), UUID.randomUUID());

        PostingResult result = ledger.post(transfer(wallet, other, 601));

        assertThat(result).isEqualTo(new InsufficientFunds(wallet, vnd(600), vnd(601)));
        assertThat(ledger.post(transfer(wallet, other, 600))).isInstanceOf(Posted.class);
    }

    @Test
    void releasedHoldGivesTheMoneyBackOnce() {
        UUID wallet = fundedWallet(1_000);
        UUID reference = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(400), reference);

        assertThat(ledger.releaseHold(reference)).isTrue();
        assertThat(ledger.releaseHold(reference)).isFalse();

        assertThat(heldBy(wallet)).isEqualTo(vnd(0));
        assertThat(statusOf(reference)).isEqualTo("RELEASED");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void capturedHoldMovesTheHeldMoneyAndClosesTheHold() {
        UUID wallet = fundedWallet(1_000);
        UUID merchant = ledger.openAccount(VND, owner).id();
        UUID reference = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(400), reference);

        CaptureResult result = ledger.captureHold(reference, transfer(wallet, merchant, 400));

        assertThat(result).isInstanceOf(CaptureResult.Captured.class);
        AccountView account = ledger.findAccount(wallet).orElseThrow();
        assertThat(account.balance()).isEqualTo(vnd(600));
        assertThat(account.held()).isEqualTo(vnd(0));
        assertThat(ledger.findAccount(merchant).orElseThrow().balance()).isEqualTo(vnd(400));
        assertThat(statusOf(reference)).isEqualTo("CAPTURED");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void walletWhoseWholeBalanceIsHeldCanStillBeCaptured() {
        UUID wallet = fundedWallet(400);
        UUID merchant = ledger.openAccount(VND, owner).id();
        UUID reference = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(400), reference);

        assertThat(ledger.captureHold(reference, transfer(wallet, merchant, 400)))
                .isInstanceOf(CaptureResult.Captured.class);
        assertThat(ledger.findAccount(wallet).orElseThrow().balance()).isEqualTo(vnd(0));
    }

    @Test
    void decisionAfterTheHoldIsClosedHasNoEffect() {
        UUID wallet = fundedWallet(1_000);
        UUID merchant = ledger.openAccount(VND, owner).id();
        UUID released = UUID.randomUUID();
        UUID captured = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(100), released);
        ledger.placeHold(wallet, vnd(200), captured);
        ledger.releaseHold(released);
        ledger.captureHold(captured, transfer(wallet, merchant, 200));

        assertThat(ledger.captureHold(released, transfer(wallet, merchant, 100)))
                .isEqualTo(new CaptureResult.HoldNotActive(released));
        assertThat(ledger.captureHold(captured, transfer(wallet, merchant, 200)))
                .isEqualTo(new CaptureResult.HoldNotActive(captured));
        assertThat(ledger.releaseHold(captured)).isFalse();

        assertThat(ledger.findAccount(wallet).orElseThrow().balance()).isEqualTo(vnd(800));
        assertThat(ledger.findAccount(merchant).orElseThrow().balance()).isEqualTo(vnd(200));
    }

    @Test
    void captureThatCannotBePostedLeavesTheHoldActive() {
        UUID wallet = fundedWallet(1_000);
        UUID unknown = UUID.randomUUID();
        UUID reference = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(400), reference);

        CaptureResult result = ledger.captureHold(reference, transfer(wallet, unknown, 400));

        assertThat(result).isEqualTo(new CaptureResult.Rejected(new AccountNotFound(unknown)));
        assertThat(heldBy(wallet)).isEqualTo(vnd(400));
        assertThat(statusOf(reference)).isEqualTo("ACTIVE");
    }

    @Test
    void captureMustTakeExactlyTheHeldAmount() {
        UUID wallet = fundedWallet(1_000);
        UUID merchant = ledger.openAccount(VND, owner).id();
        UUID reference = UUID.randomUUID();
        ledger.placeHold(wallet, vnd(400), reference);

        assertThatThrownBy(() -> ledger.captureHold(reference, transfer(wallet, merchant, 399)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(statusOf(reference)).isEqualTo("ACTIVE");
    }

    @Test
    void captureAndReleaseRacingOnOneHoldHaveExactlyOneWinner() throws Exception {
        UUID merchant = ledger.openAccount(VND, owner).id();
        int rounds = 50;
        for (int round = 0; round < rounds; round++) {
            UUID wallet = fundedWallet(100);
            UUID reference = UUID.randomUUID();
            ledger.placeHold(wallet, vnd(100), reference);

            List<Object> outcomes = runTogether(List.of(
                    () -> ledger.captureHold(reference, transfer(wallet, merchant, 100)),
                    () -> ledger.releaseHold(reference)));

            boolean captured = outcomes.get(0) instanceof CaptureResult.Captured;
            boolean released = Boolean.TRUE.equals(outcomes.get(1));
            assertThat(captured ^ released)
                    .as("round %d: exactly one of capture and release wins, got %s", round, outcomes)
                    .isTrue();
            assertThat(ledger.findAccount(wallet).orElseThrow().balance()).isEqualTo(vnd(captured ? 0 : 100));
            assertThat(heldBy(wallet)).isEqualTo(vnd(0));
        }
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void holdsAndTransfersRacingOnOneWalletNeverSpendMoreThanItHas() throws Exception {
        UUID wallet = fundedWallet(1_000);
        UUID other = ledger.openAccount(VND, owner).id();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> ledger.placeHold(wallet, vnd(100), UUID.randomUUID()));
            tasks.add(() -> ledger.post(transfer(wallet, other, 100)));
        }

        List<Object> outcomes = runTogether(tasks);

        long held =
                outcomes.stream().filter(HoldResult.Placed.class::isInstance).count();
        long transferred = outcomes.stream().filter(Posted.class::isInstance).count();
        assertThat(held + transferred).isEqualTo(10);
        AccountView account = ledger.findAccount(wallet).orElseThrow();
        assertThat(account.balance()).isEqualTo(vnd(1_000 - 100 * transferred));
        assertThat(account.held()).isEqualTo(vnd(100 * held));
        assertThat(account.available()).isEqualTo(vnd(0));
        assertThat(invariants.violations()).isEmpty();
    }

    /** Runs the tasks on virtual threads released together, and returns their results in task order. */
    private static List<Object> runTogether(List<? extends Callable<?>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (Callable<?> task : tasks) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<?> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private UUID fundedWallet(long amount) {
        UUID wallet = ledger.openAccount(VND, owner).id();
        UUID funding = ledger.systemAccountId(SystemAccount.FUNDING);
        assertThat(ledger.post(new PostingRequest(
                        TransactionType.DEPOSIT,
                        null,
                        List.of(new Posting(funding, vnd(-amount)), new Posting(wallet, vnd(amount))))))
                .isInstanceOf(Posted.class);
        return wallet;
    }

    private Money heldBy(UUID account) {
        return ledger.findAccount(account).orElseThrow().held();
    }

    private String statusOf(UUID reference) {
        return jdbc.sql("SELECT status FROM holds WHERE reference = :reference")
                .param("reference", reference)
                .query(String.class)
                .single();
    }

    private static PostingRequest transfer(UUID source, UUID target, long amount) {
        return new PostingRequest(
                TransactionType.TRANSFER,
                null,
                List.of(new Posting(source, vnd(-amount)), new Posting(target, vnd(amount))));
    }

    private static Money vnd(long amount) {
        return Money.of(amount, VND);
    }
}
