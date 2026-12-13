package dev.ledgerly.payments.internal.application;

import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.shared.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

/** Outcome of a refund. Unless it was refunded, nothing changed. */
public sealed interface RefundResult {

    record Refunded(UUID refundId, UUID paymentId, Money amount, Instant createdAt) implements RefundResult {}

    /** No such payment, or one the requester may not see. */
    record PaymentNotFound() implements RefundResult {}

    /** The requester sees the payment, as the customer who paid, but only the merchant may refund it. */
    record NotTheMerchant() implements RefundResult {}

    /** An API key of the merchant without the scope for this. */
    record MissingScope(String scope) implements RefundResult {}

    record NotCaptured(PaymentStatus status) implements RefundResult {}

    /** The refunds would add up to more than the payment: {@code left} can still be refunded. */
    record ExceedsPayment(Money left) implements RefundResult {}

    record CurrencyMismatch(Currency paymentCurrency, Currency refundCurrency) implements RefundResult {}
}
