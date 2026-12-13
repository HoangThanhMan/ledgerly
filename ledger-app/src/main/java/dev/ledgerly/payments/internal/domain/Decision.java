package dev.ledgerly.payments.internal.domain;

/** What to do with a payment that waits for a decision. */
public sealed interface Decision {

    /** Capture the held money into the merchant's clearing account. */
    record Approve() implements Decision {}

    /** Give the held money back. */
    record Decline(DeclineReason reason) implements Decision {}

    /** Keep the money held until an operator decides. Only a payment still being screened can be sent to review. */
    record Review() implements Decision {}
}
