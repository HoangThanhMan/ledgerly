package dev.ledgerly.payments.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PlanLimitsTest {

    private final PlanLimits limits = new PlanLimits(1_000, 10_000);

    @Test
    void paymentUpToTheLimitOfThePlanIsApproved() {
        assertThat(limits.decide(1_000, false)).isEqualTo(new Decision.Approve());
        assertThat(limits.decide(10_000, true)).isEqualTo(new Decision.Approve());
    }

    @Test
    void paymentOverTheLimitOfThePlanGoesToReview() {
        assertThat(limits.decide(1_001, false)).isEqualTo(new Decision.Review());
        assertThat(limits.decide(10_001, true)).isEqualTo(new Decision.Review());
    }

    @Test
    void limitsMustBePositive() {
        assertThatThrownBy(() -> new PlanLimits(0, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
