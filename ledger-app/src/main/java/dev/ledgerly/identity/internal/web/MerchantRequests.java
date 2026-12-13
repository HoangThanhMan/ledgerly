package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.internal.application.MerchantService.Plan;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** The request bodies of the merchant endpoints. */
final class MerchantRequests {

    private MerchantRequests() {}

    @Schema(description = "A new merchant.")
    record CreateMerchant(
            @NotBlank @Size(max = 100) @Schema(description = "The merchant's name.", example = "Phở 24")
            String name) {}

    @Schema(description = "The merchant the new token is to act for.")
    record SwitchMerchant(
            @NotNull @Schema(description = "A merchant the caller is a member of.")
            UUID merchantId) {}

    @Schema(description = "The email to invite to the merchant, and the role it is to have there.")
    record Invite(
            @NotBlank @Email @Size(max = 254) @Schema(
                    description = "The email the invited user signs in with, or will sign up with.",
                    example = "an@example.com")
            String email,

            @NotNull @Schema(description = "OWNER manages members and API keys; STAFF only looks.")
            MemberRole role) {}

    @Schema(description = "The plan to put the merchant on.")
    record ChangePlan(
            @NotNull @Schema(description = "FREE or PRO.") Plan plan) {}

    @Schema(description = "A new API key.")
    record CreateApiKey(
            @NotBlank @Size(max = 100) @Schema(description = "What the key is for.", example = "checkout server")
            String name,

            @NotEmpty @Schema(description = "What the key may be used for: payments:read, payments:write.")
            List<@NotBlank String> scopes) {}
}
