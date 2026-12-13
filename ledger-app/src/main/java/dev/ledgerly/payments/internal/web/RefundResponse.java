package dev.ledgerly.payments.internal.web;

import dev.ledgerly.payments.internal.application.RefundResult;
import dev.ledgerly.payments.internal.application.RefundView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "A refund: money given back to the customer's wallet.")
record RefundResponse(
        @Schema(description = "Id of the refund.", example = "01a11ad9-81b2-7d4e-8f90-1a2b3c4d5e6f")
        UUID id,

        @Schema(description = "The payment refunded.") UUID paymentId,

        @Schema(description = "Amount given back, as a string of minor units.", example = "50000")
        String amount,

        @Schema(description = "ISO 4217 code of the currency.", example = "VND")
        String currency,

        @Schema(description = "When the money was given back.")
        Instant createdAt) {

    static RefundResponse from(RefundResult.Refunded refund) {
        return new RefundResponse(
                refund.refundId(),
                refund.paymentId(),
                Long.toString(refund.amount().amount()),
                refund.amount().currency().getCurrencyCode(),
                refund.createdAt());
    }

    static RefundResponse from(RefundView refund) {
        return new RefundResponse(
                refund.id(),
                refund.paymentId(),
                Long.toString(refund.amount().amount()),
                refund.amount().currency().getCurrencyCode(),
                refund.createdAt());
    }
}
