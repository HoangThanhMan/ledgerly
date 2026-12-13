package dev.ledgerly.payments.internal.application;

/** What a requester gets when it asks for a payment. */
public sealed interface PaymentLookup {

    record Found(PaymentView payment) implements PaymentLookup {}

    /** No such payment, or one the requester may not see: the two are not told apart. */
    record NotFound() implements PaymentLookup {}

    /** The requester is an API key of the merchant, but without the scope for this. */
    record MissingScope(String scope) implements PaymentLookup {}
}
