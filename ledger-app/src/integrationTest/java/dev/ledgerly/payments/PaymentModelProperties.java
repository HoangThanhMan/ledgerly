package dev.ledgerly.payments;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.Requester;
import dev.ledgerly.identity.Role;
import dev.ledgerly.identity.TestUsers;
import dev.ledgerly.identity.internal.application.MerchantService;
import dev.ledgerly.ledger.AccountView;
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
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.lifecycle.AfterProperty;
import net.jqwik.api.lifecycle.BeforeProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestContextManager;

/**
 * Model-based test of holds, payments, decisions and refunds: random sequences of commands run against the real
 * system and against a model of a few numbers, two wallets with a balance and a held amount, a clearing balance and a
 * list of payments. After every command the outcome and all those numbers must agree.
 *
 * <p>jqwik shrinks a failing sequence to the shortest one that still fails and prints the seed to replay it.
 */
class PaymentModelProperties extends AbstractIntegrationTest {

    private static final Currency VND = Currency.getInstance("VND");
    private static final int WALLETS = 2;

    @Autowired
    @SuppressWarnings("NullAway.Init")
    private PaymentService payments;

    @Autowired
    @SuppressWarnings("NullAway.Init")
    private PaymentDecisions decisions;

    @Autowired
    @SuppressWarnings("NullAway.Init")
    private RefundService refunds;

    @Autowired
    @SuppressWarnings("NullAway.Init")
    private MerchantService merchants;

    @Autowired
    @SuppressWarnings("NullAway.Init")
    private LedgerApi ledger;

    @Autowired
    @SuppressWarnings("NullAway.Init")
    private JdbcClient jdbc;

    sealed interface Command {}

    record Deposit(int wallet, long amount) implements Command {}

    record Transfer(int source, long amount) implements Command {}

    record Pay(int wallet, long amount) implements Command {}

    /** A decision on the payment at this index of the payments made so far, modulo their number. */
    record Decide(int payment, Kind kind) implements Command {}

    record Refund(int payment, long amount) implements Command {}

    enum Kind {
        APPROVE(PaymentStatus.PENDING_RISK),
        DECLINE(PaymentStatus.PENDING_RISK),
        REVIEW(PaymentStatus.PENDING_RISK),
        TIME_OUT(PaymentStatus.PENDING_RISK),
        OPERATOR_APPROVES(PaymentStatus.IN_REVIEW),
        OPERATOR_DECLINES(PaymentStatus.IN_REVIEW),
        REVIEW_EXPIRES(PaymentStatus.IN_REVIEW);

        final PaymentStatus expected;

        Kind(PaymentStatus expected) {
            this.expected = expected;
        }

        Decision decision() {
            return switch (this) {
                case APPROVE, OPERATOR_APPROVES -> new Decision.Approve();
                case DECLINE -> new Decision.Decline(DeclineReason.RISK_DECLINED);
                case REVIEW -> new Decision.Review();
                case TIME_OUT -> new Decision.Decline(DeclineReason.RISK_TIMEOUT);
                case OPERATOR_DECLINES -> new Decision.Decline(DeclineReason.REVIEW_DECLINED);
                case REVIEW_EXPIRES -> new Decision.Decline(DeclineReason.REVIEW_EXPIRED);
            };
        }
    }

    enum Outcome {
        DONE,
        INSUFFICIENT_FUNDS,
        NO_PAYMENT,
        NOT_APPLIED,
        NOT_CAPTURED,
        EXCEEDS_PAYMENT
    }

    /** What the model knows of a payment. */
    static final class ModelPayment {
        final int wallet;
        final long amount;
        PaymentStatus status = PaymentStatus.PENDING_RISK;
        long refunded;

        ModelPayment(int wallet, long amount) {
            this.wallet = wallet;
            this.amount = amount;
        }
    }

    /** The model: two wallets, a clearing account and the payments. */
    static final class Model {
        final long[] balance = new long[WALLETS];
        final long[] held = new long[WALLETS];
        long clearing;
        final List<ModelPayment> payments = new ArrayList<>();
    }

    /** jqwik is not a JUnit Jupiter engine, so the Spring extension does not run: wire the fields by hand. */
    @BeforeProperty
    void injectSpringBeans() throws Exception {
        new TestContextManager(getClass()).prepareTestInstance(this);
    }

    @AfterProperty
    void ledgerIsSound() {
        assertThat(new InvariantChecker(jdbc).violations()).isEmpty();
    }

    @Property(tries = 1000)
    void paymentsBehaveLikeTheModel(@ForAll("commands") List<Command> commands) {
        Caller customer = TestUsers.customer(jdbc);
        UUID merchant = merchants
                .create(TestUsers.create(jdbc), "Model Shop")
                .merchant()
                .id();
        Requester merchantSide = new Requester.User(
                new Caller(customer.userId(), Role.CUSTOMER, new Caller.Acting(merchant, MemberRole.OWNER)));
        List<UUID> wallets = new ArrayList<>();
        for (int i = 0; i < WALLETS; i++) {
            wallets.add(ledger.openAccount(VND, customer.userId()).id());
        }
        UUID clearing = ledger.clearingAccount(merchant, VND);
        List<UUID> paymentIds = new ArrayList<>();
        Model model = new Model();

        for (Command command : commands) {
            Outcome expected = applyToModel(model, command);
            Outcome actual = applyToSystem(customer, merchant, merchantSide, wallets, paymentIds, command);

            assertThat(actual).as("outcome of %s", command).isEqualTo(expected);
            for (int i = 0; i < WALLETS; i++) {
                AccountView wallet = ledger.findAccount(wallets.get(i)).orElseThrow();
                assertThat(wallet.balance().amount())
                        .as("balance of wallet %d after %s", i, command)
                        .isEqualTo(model.balance[i]);
                assertThat(wallet.held().amount())
                        .as("held in wallet %d after %s", i, command)
                        .isEqualTo(model.held[i]);
            }
            assertThat(ledger.findAccount(clearing).orElseThrow().balance().amount())
                    .as("clearing balance after %s", command)
                    .isEqualTo(model.clearing);
        }
    }

    /** Payments are made more often than anything else, so the decisions and refunds have something to act on. */
    @Provide
    Arbitrary<List<Command>> commands() {
        Arbitrary<Integer> wallet = Arbitraries.integers().between(0, WALLETS - 1);
        Arbitrary<Integer> payment = Arbitraries.integers().between(0, 9);
        Arbitrary<Command> deposit = Combinators.combine(
                        wallet, Arbitraries.longs().between(1, 1_000))
                .as(Deposit::new);
        Arbitrary<Command> transfer =
                Combinators.combine(wallet, Arbitraries.longs().between(1, 400)).as(Transfer::new);
        Arbitrary<Command> pay =
                Combinators.combine(wallet, Arbitraries.longs().between(1, 600)).as(Pay::new);
        Arbitrary<Command> decide =
                Combinators.combine(payment, Arbitraries.of(Kind.class)).as(Decide::new);
        Arbitrary<Command> refund = Combinators.combine(
                        payment, Arbitraries.longs().between(1, 400))
                .as(Refund::new);
        return Arbitraries.frequencyOf(
                        Tuple.of(3, deposit),
                        Tuple.of(1, transfer),
                        Tuple.of(3, pay),
                        Tuple.of(4, decide),
                        Tuple.of(2, refund))
                .list()
                .ofMinSize(1)
                .ofMaxSize(25);
    }

    private static Outcome applyToModel(Model model, Command command) {
        switch (command) {
            case Deposit(int wallet, long amount) -> {
                model.balance[wallet] += amount;
                return Outcome.DONE;
            }
            case Transfer(int source, long amount) -> {
                if (model.balance[source] - model.held[source] < amount) {
                    return Outcome.INSUFFICIENT_FUNDS;
                }
                model.balance[source] -= amount;
                model.balance[1 - source] += amount;
                return Outcome.DONE;
            }
            case Pay(int wallet, long amount) -> {
                if (model.balance[wallet] - model.held[wallet] < amount) {
                    return Outcome.INSUFFICIENT_FUNDS;
                }
                model.held[wallet] += amount;
                model.payments.add(new ModelPayment(wallet, amount));
                return Outcome.DONE;
            }
            case Decide(int index, Kind kind) -> {
                if (model.payments.isEmpty()) {
                    return Outcome.NO_PAYMENT;
                }
                ModelPayment payment = model.payments.get(index % model.payments.size());
                if (payment.status != kind.expected) {
                    return Outcome.NOT_APPLIED;
                }
                switch (kind.decision()) {
                    case Decision.Approve approve -> {
                        model.held[payment.wallet] -= payment.amount;
                        model.balance[payment.wallet] -= payment.amount;
                        model.clearing += payment.amount;
                        payment.status = PaymentStatus.CAPTURED;
                    }
                    case Decision.Decline decline -> {
                        model.held[payment.wallet] -= payment.amount;
                        payment.status = PaymentStatus.DECLINED;
                    }
                    case Decision.Review review -> payment.status = PaymentStatus.IN_REVIEW;
                }
                return Outcome.DONE;
            }
            case Refund(int index, long amount) -> {
                if (model.payments.isEmpty()) {
                    return Outcome.NO_PAYMENT;
                }
                ModelPayment payment = model.payments.get(index % model.payments.size());
                if (payment.status != PaymentStatus.CAPTURED) {
                    return Outcome.NOT_CAPTURED;
                }
                if (payment.refunded + amount > payment.amount) {
                    return Outcome.EXCEEDS_PAYMENT;
                }
                payment.refunded += amount;
                model.clearing -= amount;
                model.balance[payment.wallet] += amount;
                return Outcome.DONE;
            }
        }
    }

    private Outcome applyToSystem(
            Caller customer,
            UUID merchant,
            Requester merchantSide,
            List<UUID> wallets,
            List<UUID> paymentIds,
            Command command) {
        return switch (command) {
            case Deposit(int wallet, long amount) -> {
                UUID funding = ledger.systemAccountId(SystemAccount.FUNDING);
                assertThat(ledger.post(new PostingRequest(
                                TransactionType.DEPOSIT,
                                null,
                                List.of(
                                        new Posting(funding, vnd(-amount)),
                                        new Posting(wallets.get(wallet), vnd(amount))))))
                        .isInstanceOf(PostingResult.Posted.class);
                yield Outcome.DONE;
            }
            case Transfer(int source, long amount) ->
                switch (ledger.post(new PostingRequest(
                        TransactionType.TRANSFER,
                        null,
                        List.of(
                                new Posting(wallets.get(source), vnd(-amount)),
                                new Posting(wallets.get(1 - source), vnd(amount)))))) {
                    case PostingResult.Posted posted -> Outcome.DONE;
                    case PostingResult.InsufficientFunds funds -> Outcome.INSUFFICIENT_FUNDS;
                    case PostingResult.Rejected other -> throw new AssertionError("unexpected " + other);
                };
            case Pay(int wallet, long amount) ->
                switch (payments.create(customer, merchant, wallets.get(wallet), vnd(amount), null)) {
                    case CreatePaymentResult.Accepted accepted -> {
                        paymentIds.add(accepted.payment().id());
                        yield Outcome.DONE;
                    }
                    case CreatePaymentResult.InsufficientFunds funds -> Outcome.INSUFFICIENT_FUNDS;
                    case CreatePaymentResult other -> throw new AssertionError("unexpected " + other);
                };
            case Decide(int index, Kind kind) -> {
                if (paymentIds.isEmpty()) {
                    yield Outcome.NO_PAYMENT;
                }
                UUID payment = paymentIds.get(index % paymentIds.size());
                yield decisions.apply(payment, kind.expected, kind.decision()) ? Outcome.DONE : Outcome.NOT_APPLIED;
            }
            case Refund(int index, long amount) -> {
                if (paymentIds.isEmpty()) {
                    yield Outcome.NO_PAYMENT;
                }
                UUID payment = paymentIds.get(index % paymentIds.size());
                yield switch (refunds.refund(merchantSide, payment, vnd(amount))) {
                    case RefundResult.Refunded refunded -> Outcome.DONE;
                    case RefundResult.NotCaptured notCaptured -> Outcome.NOT_CAPTURED;
                    case RefundResult.ExceedsPayment exceeds -> Outcome.EXCEEDS_PAYMENT;
                    case RefundResult other -> throw new AssertionError("unexpected " + other);
                };
            }
        };
    }

    private static Money vnd(long amount) {
        return Money.of(amount, VND);
    }
}
