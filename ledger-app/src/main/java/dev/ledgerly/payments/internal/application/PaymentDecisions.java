package dev.ledgerly.payments.internal.application;

import dev.ledgerly.ledger.CaptureResult;
import dev.ledgerly.ledger.LedgerApi;
import dev.ledgerly.ledger.Posting;
import dev.ledgerly.ledger.PostingRequest;
import dev.ledgerly.ledger.TransactionType;
import dev.ledgerly.payments.internal.domain.Decision;
import dev.ledgerly.payments.internal.domain.DeclineReason;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.payments.internal.persistence.PaymentRepository;
import dev.ledgerly.payments.internal.persistence.PaymentRepository.PaymentRow;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The one place a payment's status changes. Screening, the deadline sweeper and operators all decide through
 * {@link #apply}, and the payment row is locked in the status the decider expects: of two decisions racing on one
 * payment, exactly one takes effect.
 */
@Service
public class PaymentDecisions {

    private final PaymentRepository payments;
    private final LedgerApi ledger;
    private final Duration reviewTimeout;
    private final MeterRegistry meters;

    PaymentDecisions(
            PaymentRepository payments,
            LedgerApi ledger,
            @Value("${ledgerly.payments.review-timeout:24h}") Duration reviewTimeout,
            MeterRegistry meters) {
        this.payments = payments;
        this.ledger = ledger;
        this.reviewTimeout = reviewTimeout;
        this.meters = meters;
    }

    /**
     * Applies the decision if the payment is still in the expected status, in one database transaction with the
     * money it moves.
     *
     * <p>Once the deadline of that status has passed, the only decision left is to decline: a decision that comes
     * late, such as screening by a worker that was down or an operator's approval in the moment before the sweeper
     * runs, declines the payment for its timeout instead. An undecided payment never goes through.
     *
     * @return whether this decision took effect: false if the payment does not exist, another decision came first,
     *     or the payment was declined for its deadline instead
     */
    @Transactional
    public boolean apply(UUID paymentId, PaymentStatus expected, Decision decision) {
        requireValid(expected, decision);
        return decide(payments.lockIn(paymentId, expected), expected, decision);
    }

    /**
     * Like {@link #apply}, but passes over a payment another transaction holds instead of waiting for it, and
     * returns false. For the background jobs: several workers screening the same queue never queue up behind each
     * other, nor behind an operator's review; the payment is picked up in a later round if it is still waiting.
     */
    @Transactional
    public boolean applyUnlessBusy(UUID paymentId, PaymentStatus expected, Decision decision) {
        requireValid(expected, decision);
        return decide(payments.lockInUnlessBusy(paymentId, expected), expected, decision);
    }

    private static void requireValid(PaymentStatus expected, Decision decision) {
        if (decision instanceof Decision.Review && expected != PaymentStatus.PENDING_RISK) {
            throw new IllegalArgumentException("only a payment being screened can go to review, not one " + expected);
        }
    }

    private boolean decide(Optional<PaymentRepository.Locked> locked, PaymentStatus expected, Decision decision) {
        if (locked.isEmpty()) {
            return false;
        }
        PaymentRow payment = locked.get().payment();
        if (locked.get().overdue() && !(decision instanceof Decision.Decline)) {
            decline(payment, expected, DeclineReason.timedOut(expected));
            return false;
        }
        switch (decision) {
            case Decision.Approve approve -> {
                capture(payment);
                record(payment, expected, PaymentStatus.CAPTURED);
            }
            case Decision.Decline decline -> decline(payment, expected, decline.reason());
            case Decision.Review review -> {
                payments.markInReview(payment.id(), Instant.now().plus(reviewTimeout));
                record(payment, expected, PaymentStatus.IN_REVIEW);
            }
        }
        return true;
    }

    private void decline(PaymentRow payment, PaymentStatus expected, DeclineReason reason) {
        if (!ledger.releaseHold(payment.id())) {
            throw new IllegalStateException(
                    "payment " + payment.id() + " was " + expected + " but its hold was no longer active");
        }
        payments.markDeclined(payment.id(), reason);
        record(payment, expected, PaymentStatus.DECLINED);
    }

    private void capture(PaymentRow payment) {
        UUID clearing =
                ledger.clearingAccount(payment.merchantId(), payment.amount().currency());
        PostingRequest request = new PostingRequest(
                TransactionType.PAYMENT_CAPTURE,
                payment.id().toString(),
                List.of(
                        new Posting(payment.walletId(), payment.amount().negate()),
                        new Posting(clearing, payment.amount())));
        switch (ledger.captureHold(payment.id(), request)) {
            case CaptureResult.Captured captured -> payments.markCaptured(payment.id(), captured.transactionId());
            // The payment row is locked in a waiting status, so its hold must be active and payable.
            case CaptureResult.HoldNotActive notActive ->
                throw new IllegalStateException("payment " + payment.id() + " is waiting but its hold is closed");
            case CaptureResult.Rejected rejected ->
                throw new IllegalStateException(
                        "capturing payment " + payment.id() + " was rejected by the ledger: " + rejected.reason());
        }
    }

    /** Counts the transition, and how long a decided payment waited, once the transaction has committed. */
    private void record(PaymentRow payment, PaymentStatus from, PaymentStatus to) {
        Counter transitions = Counter.builder("ledgerly.payments.transitions")
                .description("Payments that changed status, by the status they left and the one they entered")
                .tag("from", from.name().toLowerCase(Locale.ROOT))
                .tag("to", to.name().toLowerCase(Locale.ROOT))
                .register(meters);
        Timer untilDecided = Timer.builder("ledgerly.payments.time.to.decision")
                .description("Time from a payment's creation to its final status")
                .tag("outcome", to.name().toLowerCase(Locale.ROOT))
                .register(meters);
        boolean finalStatus = to == PaymentStatus.CAPTURED || to == PaymentStatus.DECLINED;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                transitions.increment();
                if (finalStatus) {
                    untilDecided.record(Duration.between(payment.createdAt(), Instant.now()));
                }
            }
        });
    }
}
