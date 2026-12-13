package dev.ledgerly.payments.internal.application;

import dev.ledgerly.shared.Money;
import java.util.Currency;
import java.util.UUID;

/** Outcome of creating a payment. Only an accepted payment was written. */
public sealed interface CreatePaymentResult {

    /** The money is held and the payment waits for its decision. */
    record Accepted(PaymentView payment) implements CreatePaymentResult {}

    record MerchantNotFound(UUID merchantId) implements CreatePaymentResult {}

    /** The wallet does not exist, or is not the caller's. */
    record WalletNotFound(UUID walletId) implements CreatePaymentResult {}

    record InsufficientFunds(UUID walletId, Money available, Money requested) implements CreatePaymentResult {}

    record CurrencyMismatch(UUID walletId, Currency walletCurrency, Currency requestedCurrency)
            implements CreatePaymentResult {}
}
