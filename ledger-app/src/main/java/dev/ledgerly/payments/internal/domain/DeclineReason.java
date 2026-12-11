package dev.ledgerly.payments.internal.domain;

/** Why a payment was declined, as the API shows it. */
public enum DeclineReason {
    /** Screening declined it. */
    RISK_DECLINED("risk-declined"),
    /** Screening did not decide before the deadline. Failing closed: an undecided payment never goes through. */
    RISK_TIMEOUT("risk-timeout"),
    /** An operator declined it. */
    REVIEW_DECLINED("review-declined"),
    /** No operator decided before the review deadline. */
    REVIEW_EXPIRED("review-expired");

    private final String code;

    DeclineReason(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** The reason a payment waiting in {@code status} is declined with once its deadline has passed. */
    public static DeclineReason timedOut(PaymentStatus status) {
        return switch (status) {
            case PENDING_RISK -> RISK_TIMEOUT;
            case IN_REVIEW -> REVIEW_EXPIRED;
            case CAPTURED, DECLINED -> throw new IllegalArgumentException("a " + status + " payment has no deadline");
        };
    }

    public static DeclineReason ofCode(String code) {
        for (DeclineReason reason : values()) {
            if (reason.code.equals(code)) {
                return reason;
            }
        }
        throw new IllegalArgumentException("unknown decline reason " + code);
    }
}
