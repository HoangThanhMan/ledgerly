package dev.ledgerly.payments.internal.domain;

/** Where a payment is in its life. {@code CAPTURED} and {@code DECLINED} are final. */
public enum PaymentStatus {
    /** The money is held; the payment waits for screening. */
    PENDING_RISK,
    /** Screening asked for a person to look: the money stays held until an operator decides. */
    IN_REVIEW,
    /** The held money went to the merchant. */
    CAPTURED,
    /** The held money went back to the wallet. */
    DECLINED
}
