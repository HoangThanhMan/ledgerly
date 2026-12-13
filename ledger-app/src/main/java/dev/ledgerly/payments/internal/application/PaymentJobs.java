package dev.ledgerly.payments.internal.application;

import dev.ledgerly.identity.Merchants;
import dev.ledgerly.payments.internal.domain.Decision;
import dev.ledgerly.payments.internal.domain.DeclineReason;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.payments.internal.domain.PlanLimits;
import dev.ledgerly.payments.internal.persistence.PaymentRepository;
import dev.ledgerly.payments.internal.persistence.PaymentRepository.Overdue;
import dev.ledgerly.payments.internal.persistence.PaymentRepository.PaymentRow;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The background work of payments: screening waiting payments, and declining the ones nobody decided in time.
 *
 * <p>Several worker instances may run these at once. They need no lock of their own: each decision goes through
 * {@link PaymentDecisions#applyUnlessBusy}, so a payment two instances pick up is decided by whichever locks it
 * first; the other one passes over it without waiting, and finds it decided if it looks again.
 *
 * <p>Each payment is decided in a transaction of its own. One that fails, for data that makes no sense, is logged and
 * left for the next round; the payments behind it in the queue are still decided.
 */
@RunsIn(AppRole.WORKER)
@Component
public class PaymentJobs {

    private static final Logger log = LoggerFactory.getLogger(PaymentJobs.class);

    private final PaymentRepository payments;
    private final PaymentDecisions decisions;
    private final Merchants merchants;
    private final PlanLimits limits;
    private final int batchSize;

    PaymentJobs(
            PaymentRepository payments,
            PaymentDecisions decisions,
            Merchants merchants,
            @Value("${ledgerly.payments.limits.free:2000000}") long freeLimit,
            @Value("${ledgerly.payments.limits.pro:20000000}") long proLimit,
            @Value("${ledgerly.payments.batch-size:100}") int batchSize) {
        this.payments = payments;
        this.decisions = decisions;
        this.merchants = merchants;
        this.limits = new PlanLimits(freeLimit, proLimit);
        this.batchSize = batchSize;
    }

    /**
     * Screens the payments waiting for it. Stands in for risk screening: up to the limit of the merchant's plan a
     * payment is approved, above it an operator decides.
     *
     * @return how many payments this call decided
     */
    public int screenPending() {
        List<PaymentRow> pending = payments.pending(batchSize);
        // The plans of all the batch's merchants in one query, rather than one query per payment.
        Map<UUID, Merchants.Plan> plans = merchants.plans(
                pending.stream().map(PaymentRow::merchantId).distinct().toList());
        int decided = 0;
        for (PaymentRow payment : pending) {
            boolean paidPlan = plans.get(payment.merchantId()) == Merchants.Plan.PRO;
            Decision decision = limits.decide(payment.amount().amount(), paidPlan);
            try {
                if (decisions.applyUnlessBusy(payment.id(), PaymentStatus.PENDING_RISK, decision)) {
                    decided++;
                }
            } catch (RuntimeException e) {
                log.error("Could not screen payment {}", payment.id(), e);
            }
        }
        return decided;
    }

    /**
     * Declines the payments still waiting after their deadline: screening that never answered (risk-timeout), or a
     * review no operator did (review-expired). Fails closed: an undecided payment never goes through.
     *
     * @return how many payments this call declined
     */
    public int declineOverdue() {
        int declined = 0;
        for (Overdue payment : payments.overdue(batchSize)) {
            Decision decline = new Decision.Decline(DeclineReason.timedOut(payment.status()));
            try {
                if (decisions.applyUnlessBusy(payment.id(), payment.status(), decline)) {
                    declined++;
                }
            } catch (RuntimeException e) {
                log.error("Could not decline overdue payment {}", payment.id(), e);
            }
        }
        return declined;
    }
}
