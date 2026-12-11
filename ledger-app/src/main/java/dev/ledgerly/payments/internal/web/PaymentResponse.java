package dev.ledgerly.payments.internal.web;

import dev.ledgerly.payments.internal.application.PaymentView;
import dev.ledgerly.payments.internal.domain.DeclineReason;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "A payment and where it is in its life.")
record PaymentResponse(
        @Schema(description = "Id of the payment.", example = "01a11ad9-80a1-7c3d-9e8f-1a2b3c4d5e6f")
        UUID id,

        @Schema(description = "The merchant paid.") UUID merchantId,

        @Schema(description = "The wallet the money comes from.")
        UUID walletId,

        @Schema(description = "Amount paid, as a string of minor units.", example = "150000")
        String amount,

        @Schema(description = "Amount refunded so far, as a string of minor units.", example = "0")
        String refundedAmount,

        @Schema(description = "ISO 4217 code of the currency.", example = "VND")
        String currency,

        @Schema(description = "The merchant's own reference, if it gave one.", example = "order-1042") @Nullable String merchantReference,

        @Schema(
                description = "PENDING_RISK: the money is held while the payment is screened. IN_REVIEW: an operator"
                        + " decides, the money stays held. CAPTURED: the merchant got the money. DECLINED: the money"
                        + " went back to the wallet. CAPTURED and DECLINED are final.",
                example = "CAPTURED",
                allowableValues = {"PENDING_RISK", "IN_REVIEW", "CAPTURED", "DECLINED"})
        String status,

        @Schema(
                description = "Why a DECLINED payment was declined: risk-declined, risk-timeout (not screened in"
                        + " time), review-declined, review-expired (no operator decided in time).",
                example = "risk-timeout")
        @Nullable String declineReason,

        @Schema(description = "When the payment was made.") Instant createdAt,

        @Schema(description = "When the payment reached its final status.") @Nullable Instant decidedAt) {

    /** Amounts travel as strings of minor units, so JavaScript clients do not round them. */
    static final String AMOUNT_PATTERN = "[1-9][0-9]{0,17}";

    static final String AMOUNT_MESSAGE = "must be a positive integer of minor units with at most 18 digits";

    static PaymentResponse from(PaymentView payment) {
        DeclineReason reason = payment.declineReason();
        return new PaymentResponse(
                payment.id(),
                payment.merchantId(),
                payment.walletId(),
                Long.toString(payment.amount().amount()),
                Long.toString(payment.refunded().amount()),
                payment.amount().currency().getCurrencyCode(),
                payment.merchantReference(),
                payment.status().name(),
                reason == null ? null : reason.code(),
                payment.createdAt(),
                payment.decidedAt());
    }
}
