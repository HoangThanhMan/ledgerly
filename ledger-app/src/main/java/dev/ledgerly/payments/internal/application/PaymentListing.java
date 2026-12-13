package dev.ledgerly.payments.internal.application;

/** What a requester gets when it asks for the payments of the merchant it acts for. */
public sealed interface PaymentListing {

    record Listed(PaymentPage page) implements PaymentListing {}

    /** A user whose token acts for no merchant: there is nothing to list for them here. */
    record NotActingForAMerchant() implements PaymentListing {}

    /** An API key of the merchant without the scope for this. */
    record MissingScope(String scope) implements PaymentListing {}
}
