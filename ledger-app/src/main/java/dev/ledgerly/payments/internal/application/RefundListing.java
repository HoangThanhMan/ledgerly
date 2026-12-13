package dev.ledgerly.payments.internal.application;

import java.util.List;

/** What a requester gets when it asks for the refunds of a payment. */
public sealed interface RefundListing {

    /** The refunds, oldest first: empty for a payment never refunded. */
    record Listed(List<RefundView> refunds) implements RefundListing {}

    /** No such payment, or one the requester may not see, as for {@link PaymentLookup.NotFound}. */
    record NotFound() implements RefundListing {}

    /** The requester is an API key of the merchant, but without the scope for this. */
    record MissingScope(String scope) implements RefundListing {}
}
