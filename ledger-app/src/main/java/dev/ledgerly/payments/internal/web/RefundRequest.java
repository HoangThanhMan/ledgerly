package dev.ledgerly.payments.internal.web;

import dev.ledgerly.shared.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Currency;

@Schema(description = "The refund to make.")
record RefundRequest(
        @Schema(
                description = "Amount to give back, as a string holding a positive integer in the minor unit of the"
                        + " currency. With the earlier refunds it may add up to the payment's amount at most.",
                example = "50000")
        @NotNull @Pattern(regexp = PaymentResponse.AMOUNT_PATTERN, message = PaymentResponse.AMOUNT_MESSAGE) String amount,

        @Schema(description = "ISO 4217 code of the currency. Must be the payment's.", example = "VND") @NotNull Currency currency) {

    Money money() {
        return Money.parsePositive(amount, currency);
    }
}
