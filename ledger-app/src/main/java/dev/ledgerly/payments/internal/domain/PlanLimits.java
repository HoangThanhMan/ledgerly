package dev.ledgerly.payments.internal.domain;

/**
 * The screening that stands in until real risk rules exist: a payment up to the limit of the merchant's plan is
 * approved, a larger one goes to an operator. It never declines on its own.
 *
 * @param free the largest amount approved without review for a merchant on the free plan, in minor units
 * @param pro the same for a merchant on the paid plan
 */
public record PlanLimits(long free, long pro) {

    public PlanLimits {
        if (free <= 0 || pro <= 0) {
            throw new IllegalArgumentException("plan limits must be positive, got " + free + " and " + pro);
        }
    }

    public Decision decide(long amount, boolean paidPlan) {
        return amount <= (paidPlan ? pro : free) ? new Decision.Approve() : new Decision.Review();
    }
}
