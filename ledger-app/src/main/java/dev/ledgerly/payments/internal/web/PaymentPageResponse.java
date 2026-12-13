package dev.ledgerly.payments.internal.web;

import dev.ledgerly.payments.internal.application.PaymentPage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * @param nextCursor value for the {@code after} parameter of the next page, or {@code null} on the last page
 */
@Schema(description = "One page of a merchant's payments.")
record PaymentPageResponse(
        @Schema(
                description = "The payments of this page, newest first. Empty when the merchant has no payments, or"
                        + " none older than `after`.")
        List<PaymentResponse> items,

        @Schema(
                description = "Pass as `after` to read the next, older page. Null when this is the last page.",
                example = "01a11ad9-80a1-7c3d-9e8f-1a2b3c4d5e6f",
                nullable = true)
        @Nullable UUID nextCursor) {

    static PaymentPageResponse from(PaymentPage page) {
        return new PaymentPageResponse(
                page.items().stream().map(PaymentResponse::from).toList(), page.nextCursor());
    }
}
