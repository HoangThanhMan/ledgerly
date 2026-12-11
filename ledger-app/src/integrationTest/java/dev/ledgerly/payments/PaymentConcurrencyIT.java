package dev.ledgerly.payments;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.MerchantDriver;
import dev.ledgerly.identity.Requester;
import dev.ledgerly.identity.Role;
import dev.ledgerly.identity.TestUsers;
import dev.ledgerly.ledger.InvariantChecker;
import dev.ledgerly.ledger.LedgerApi;
import dev.ledgerly.ledger.Posting;
import dev.ledgerly.ledger.PostingRequest;
import dev.ledgerly.ledger.PostingResult;
import dev.ledgerly.ledger.SystemAccount;
import dev.ledgerly.ledger.TransactionType;
import dev.ledgerly.payments.internal.application.CreatePaymentResult;
import dev.ledgerly.payments.internal.application.PaymentDecisions;
import dev.ledgerly.payments.internal.application.PaymentService;
import dev.ledgerly.payments.internal.application.RefundResult;
import dev.ledgerly.payments.internal.application.RefundService;
import dev.ledgerly.payments.internal.domain.Decision;
import dev.ledgerly.payments.internal.domain.DeclineReason;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Many deciders, payments and postings at once on the same rows: each payment is decided once, nothing deadlocks. */
class PaymentConcurrencyIT extends AbstractIntegrationTest {

    private static final Currency VND = Currency.getInstance("VND");

    private final PaymentService payments;
    private final PaymentDecisions decisions;
    private final RefundService refunds;
    private final LedgerApi ledger;
    private final JdbcClient jdbc;
    private final InvariantChecker invariants;
    private final Caller customer;
    private final UUID merchant;

    PaymentConcurrencyIT(
            @Autowired PaymentService payments,
            @Autowired PaymentDecisions decisions,
            @Autowired RefundService refunds,
            @Autowired LedgerApi ledger,
            @Autowired JdbcClient jdbc,
            @Autowired RestTestClient client) {
        this.payments = payments;
        this.decisions = decisions;
        this.refunds = refunds;
        this.ledger = ledger;
        this.jdbc = jdbc;
        this.invariants = new InvariantChecker(jdbc);
        this.customer = TestUsers.customer(jdbc);
        this.merchant = MerchantDriver.create(client, AuthDriver.register(client), "Busy Shop");
    }

    @Test
    void walletWithMoneyForFiftyPaymentsHoldsExactlyFifty() throws Exception {
        UUID wallet = fundedWallet(50 * 1_000);
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            tasks.add(() -> pay(wallet, 1_000));
        }

        List<Object> outcomes = runTogether(tasks);

        assertThat(outcomes.stream().filter(CreatePaymentResult.Accepted.class::isInstance))
                .hasSize(50);
        assertThat(outcomes.stream().filter(CreatePaymentResult.InsufficientFunds.class::isInstance))
                .hasSize(150);
        assertThat(ledger.findAccount(wallet).orElseThrow().available()).isEqualTo(vnd(0));
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void approvalAndTimeoutRacingOnOnePaymentHaveExactlyOneWinner() throws Exception {
        for (int round = 0; round < 50; round++) {
            UUID wallet = fundedWallet(1_000);
            UUID payment = accepted(pay(wallet, 1_000));

            List<Object> outcomes = runTogether(List.of(
                    () -> decisions.apply(payment, PaymentStatus.PENDING_RISK, new Decision.Approve()),
                    () -> decisions.apply(
                            payment, PaymentStatus.PENDING_RISK, new Decision.Decline(DeclineReason.RISK_TIMEOUT))));

            assertThat(outcomes)
                    .as("round %d: exactly one decision takes effect", round)
                    .containsExactlyInAnyOrder(true, false);
            long balance = ledger.findAccount(wallet).orElseThrow().balance().amount();
            assertThat(balance).isEqualTo(outcomes.get(0).equals(true) ? 0 : 1_000);
        }
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void duplicateApprovalsCaptureOnce() throws Exception {
        UUID wallet = fundedWallet(1_000);
        UUID payment = accepted(pay(wallet, 1_000));
        List<Callable<Object>> approvals = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            approvals.add(() -> decisions.apply(payment, PaymentStatus.PENDING_RISK, new Decision.Approve()));
        }

        List<Object> outcomes = runTogether(approvals);

        assertThat(outcomes.stream().filter(Boolean.TRUE::equals)).hasSize(1);
        assertThat(ledger.findAccount(wallet).orElseThrow().balance()).isEqualTo(vnd(0));
        assertThat(captureTransactionsOf(payment)).isOne();
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void capturesIntoOneMerchantAndTransfersOutOfTheSameWalletsDoNotDeadlock() throws Exception {
        UUID other = ledger.openAccount(VND, customer.userId()).id();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            UUID wallet = fundedWallet(2_000);
            UUID payment = accepted(pay(wallet, 1_000));
            tasks.add(() -> decisions.apply(payment, PaymentStatus.PENDING_RISK, new Decision.Approve()));
            tasks.add(() -> ledger.post(new PostingRequest(
                    TransactionType.TRANSFER,
                    null,
                    List.of(new Posting(wallet, vnd(-1_000)), new Posting(other, vnd(1_000))))));
        }

        List<Object> outcomes = runTogether(tasks);

        assertThat(outcomes.stream().filter(Boolean.TRUE::equals)).hasSize(30);
        assertThat(outcomes.stream().filter(PostingResult.Posted.class::isInstance))
                .hasSize(30);
        assertThat(ledger.findAccount(ledger.clearingAccount(merchant, VND))
                        .orElseThrow()
                        .balance()
                        .amount())
                .isGreaterThanOrEqualTo(30 * 1_000);
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void twoRefundsOfSixtyPercentRacingOnOnePaymentLetOnlyOneThrough() throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID wallet = fundedWallet(1_000);
            UUID payment = captured(wallet, 1_000);

            List<Object> outcomes = runTogether(List.of(
                    () -> refunds.refund(asMerchant(), payment, vnd(600)),
                    () -> refunds.refund(asMerchant(), payment, vnd(600))));

            assertThat(outcomes.stream().filter(RefundResult.Refunded.class::isInstance))
                    .as("round %d: %s", round, outcomes)
                    .hasSize(1);
            assertThat(outcomes.stream().filter(RefundResult.ExceedsPayment.class::isInstance))
                    .hasSize(1);
            assertThat(ledger.findAccount(wallet).orElseThrow().balance()).isEqualTo(vnd(600));
        }
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void capturesAndRefundsBetweenTheSameTwoAccountsDoNotDeadlock() throws Exception {
        UUID wallet = fundedWallet(100 * 1_000);
        List<UUID> capturedPayments = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            capturedPayments.add(captured(wallet, 1_000));
        }
        List<Callable<Object>> tasks = new ArrayList<>();
        for (UUID payment : capturedPayments) {
            // Capture moves money from wallet to clearing, refund from clearing to wallet. Both lock the two rows
            // in id order, after the row of their own payment.
            UUID pending = accepted(pay(wallet, 1_000));
            tasks.add(() -> decisions.apply(pending, PaymentStatus.PENDING_RISK, new Decision.Approve()));
            tasks.add(() -> refunds.refund(asMerchant(), payment, vnd(1_000)));
        }

        List<Object> outcomes = runTogether(tasks);

        assertThat(outcomes.stream().filter(Boolean.TRUE::equals)).hasSize(20);
        assertThat(outcomes.stream().filter(RefundResult.Refunded.class::isInstance))
                .hasSize(20);
        assertThat(ledger.findAccount(wallet).orElseThrow().balance()).isEqualTo(vnd(80 * 1_000));
        assertThat(invariants.violations()).isEmpty();
    }

    private UUID captured(UUID wallet, long amount) {
        UUID payment = accepted(pay(wallet, amount));
        assertThat(decisions.apply(payment, PaymentStatus.PENDING_RISK, new Decision.Approve()))
                .isTrue();
        return payment;
    }

    private Requester asMerchant() {
        return new Requester.User(
                new Caller(customer.userId(), Role.CUSTOMER, new Caller.Acting(merchant, MemberRole.OWNER)));
    }

    private CreatePaymentResult pay(UUID wallet, long amount) {
        return payments.create(customer, merchant, wallet, vnd(amount), null);
    }

    private static UUID accepted(CreatePaymentResult result) {
        assertThat(result).isInstanceOf(CreatePaymentResult.Accepted.class);
        return ((CreatePaymentResult.Accepted) result).payment().id();
    }

    private long captureTransactionsOf(UUID payment) {
        return jdbc.sql("SELECT count(*) FROM ledger_transactions WHERE type = 'PAYMENT_CAPTURE' AND reference = :id")
                .param("id", payment.toString())
                .query(Long.class)
                .single();
    }

    /**
     * Runs the tasks on virtual threads released together, and returns their results in task order. A task that
     * throws fails the test: a deadlock or a lock timeout is a bug here.
     */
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
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private UUID fundedWallet(long amount) {
        UUID wallet = ledger.openAccount(VND, customer.userId()).id();
        UUID funding = ledger.systemAccountId(SystemAccount.FUNDING);
        assertThat(ledger.post(new PostingRequest(
                        TransactionType.DEPOSIT,
                        null,
                        List.of(new Posting(funding, vnd(-amount)), new Posting(wallet, vnd(amount))))))
                .isInstanceOf(PostingResult.Posted.class);
        return wallet;
    }

    private static Money vnd(long amount) {
        return Money.of(amount, VND);
    }
}
