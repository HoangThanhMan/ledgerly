package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.internal.application.ApiKeyService.CreatedKey;
import dev.ledgerly.identity.internal.application.MerchantService.Membership;
import dev.ledgerly.identity.internal.application.MerchantService.MerchantView;
import dev.ledgerly.identity.internal.application.MerchantService.Plan;
import dev.ledgerly.identity.internal.persistence.ApiKeyRepository.ApiKeyRow;
import dev.ledgerly.identity.internal.persistence.InvitationRepository.InvitationRow;
import dev.ledgerly.identity.internal.persistence.MerchantRepository.MemberRow;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The response bodies of the merchant endpoints. */
final class MerchantResponses {

    private static final String PLAN = "FREE or PRO. Only an operator changes it.";
    private static final String PAYOUT_ACCOUNT = "The ledger account the merchant is paid out from.";
    private static final String MEMBER_ROLE = "OWNER manages members and API keys; STAFF only looks.";
    private static final String PREFIX = "The part of the key that is not secret: ldg_<prefix>_...";

    private MerchantResponses() {}

    @Schema(description = "A merchant.")
    record MerchantResponse(
            @Schema(description = "The merchant's id.") UUID id,
            @Schema(description = "The merchant's name.") String name,
            @Schema(description = PLAN) Plan plan,
            @Schema(description = PAYOUT_ACCOUNT) UUID payoutAccountId,

            @Schema(description = "When the merchant was created.")
            Instant createdAt) {

        static MerchantResponse from(MerchantView merchant) {
            return new MerchantResponse(
                    merchant.id(), merchant.name(), merchant.plan(), merchant.payoutAccountId(), merchant.createdAt());
        }
    }

    @Schema(description = "A merchant, and the caller's role in it.")
    record MembershipResponse(
            @Schema(description = "The merchant's id.") UUID id,
            @Schema(description = "The merchant's name.") String name,
            @Schema(description = PLAN) Plan plan,
            @Schema(description = PAYOUT_ACCOUNT) UUID payoutAccountId,

            @Schema(description = "When the merchant was created.")
            Instant createdAt,

            @Schema(description = "The caller's role in the merchant. " + MEMBER_ROLE)
            MemberRole role) {

        static MembershipResponse from(Membership membership) {
            MerchantView merchant = membership.merchant();
            return new MembershipResponse(
                    merchant.id(),
                    merchant.name(),
                    merchant.plan(),
                    merchant.payoutAccountId(),
                    merchant.createdAt(),
                    membership.role());
        }
    }

    @Schema(description = "The merchants the caller is a member of.")
    record MembershipListResponse(
            @Schema(description = "Oldest membership first.")
            List<MembershipResponse> items) {}

    @Schema(description = "A member of a merchant.")
    record MemberResponse(
            @Schema(description = "The user's id.") UUID userId,
            @Schema(description = "The user's email.") String email,
            @Schema(description = MEMBER_ROLE) MemberRole role,
            @Schema(description = "Member since.") Instant since) {

        static MemberResponse from(MemberRow member) {
            return new MemberResponse(member.userId(), member.email(), member.role(), member.since());
        }
    }

    @Schema(description = "The members of a merchant.")
    record MemberListResponse(
            @Schema(description = "Oldest member first.") List<MemberResponse> items) {}

    @Schema(description = "An invitation to join a merchant, waiting for the user with its email to accept it.")
    record InvitationResponse(
            @Schema(description = "The invitation's id.") UUID id,
            @Schema(description = "The merchant's id.") UUID merchantId,
            @Schema(description = "The merchant's name.") String merchantName,

            @Schema(description = "The email invited, in lower case.")
            String email,

            @Schema(description = "The role the user will have. " + MEMBER_ROLE)
            MemberRole role,

            @Schema(description = "When the invitation was made.")
            Instant createdAt,

            @Schema(description = "Until when it can be accepted.")
            Instant expiresAt) {

        static InvitationResponse from(InvitationRow invitation) {
            return new InvitationResponse(
                    invitation.id(),
                    invitation.merchantId(),
                    invitation.merchantName(),
                    invitation.email(),
                    invitation.role(),
                    invitation.createdAt(),
                    invitation.expiresAt());
        }
    }

    @Schema(description = "Invitations that can still be accepted.")
    record InvitationListResponse(
            @Schema(description = "Oldest first.") List<InvitationResponse> items) {}

    @Schema(description = "An API key. Its secret is shown once, when it is created, and never again.")
    record ApiKeyResponse(
            @Schema(description = "The key's id.") UUID id,
            @Schema(description = "What the key is for.") String name,

            @Schema(description = PREFIX, example = "k3j9x0aa")
            String prefix,

            @Schema(description = "What the key may be used for.")
            List<String> scopes,

            @Schema(description = "When the key was created.")
            Instant createdAt,

            @Schema(description = "When the key was revoked. Requests with it are refused since then.") @Nullable Instant revokedAt) {

        static ApiKeyResponse from(ApiKeyRow key) {
            return new ApiKeyResponse(
                    key.id(), key.name(), key.prefix(), key.scopes(), key.createdAt(), key.revokedAt());
        }
    }

    @Schema(description = "A new API key, with its secret. Store the key now: it cannot be shown again.")
    record CreatedApiKeyResponse(
            @Schema(description = "The key's id.") UUID id,
            @Schema(description = "What the key is for.") String name,

            @Schema(description = PREFIX, example = "k3j9x0aa")
            String prefix,

            @Schema(description = "What the key may be used for.")
            List<String> scopes,

            @Schema(description = "When the key was created.")
            Instant createdAt,

            @Schema(description = "The whole key. Send it as `Authorization: ApiKey <key>`.")
            String key) {

        static CreatedApiKeyResponse from(CreatedKey created) {
            ApiKeyRow key = created.key();
            return new CreatedApiKeyResponse(
                    key.id(), key.name(), key.prefix(), key.scopes(), key.createdAt(), created.secretKey());
        }
    }

    @Schema(description = "The API keys of a merchant, revoked ones included.")
    record ApiKeyListResponse(
            @Schema(description = "Oldest first.") List<ApiKeyResponse> items) {}
}
