package dev.ledgerly.payments.internal.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "An operator's decision on a payment in review.")
record ReviewRequest(
        @Schema(description = "APPROVE captures the held money, DECLINE gives it back.", example = "APPROVE") @NotNull Verdict decision) {

    enum Verdict {
        APPROVE,
        DECLINE
    }
}
