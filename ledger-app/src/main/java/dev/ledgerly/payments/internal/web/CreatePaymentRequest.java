package dev.ledgerly.payments.internal.web;

import dev.ledgerly.shared.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Currency;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "The payment to make.")
record CreatePaymentRequest(
        @Schema(description = "The merchant to pay.", example = "01a11ad9-7f02-7d4e-a1b2-3c4d5e6f7a8b") @NotNull UUID merchantId,

        @Schema(
                description = "The caller's wallet to pay from. It must have at least the amount available.",
                example = "01a11ad9-7eb8-7b3e-9d1f-2f3c6f1c2a10")
        @NotNull UUID walletId,

        @Schema(
                description = "Amount to pay, as a string holding a positive integer in the minor unit of the"
                        + " currency. No sign, no leading zeros, no decimals, at most 18 digits.",
                example = "150000")
        @NotNull @Pattern(regexp = PaymentResponse.AMOUNT_PATTERN, message = PaymentResponse.AMOUNT_MESSAGE) String amount,

        @Schema(
                description = "ISO 4217 code of the currency. Must be the wallet's. Only VND is supported.",
                example = "VND")
        @NotNull Currency currency,

        @Schema(
                description = "The merchant's own reference for the payment, such as an order number. Optional.",
                example = "order-1042")
        @Nullable @Size(min = 1, max = 100) String merchantReference) {

    Money money() {
        return Money.parsePositive(amount, currency);
    }
}
