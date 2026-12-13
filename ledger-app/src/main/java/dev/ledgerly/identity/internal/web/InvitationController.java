package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.internal.application.MerchantService;
import dev.ledgerly.identity.internal.application.MerchantService.AcceptResult;
import dev.ledgerly.identity.internal.web.MerchantResponses.InvitationListResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.InvitationResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.MembershipResponse;
import dev.ledgerly.shared.problem.ProblemException;
import dev.ledgerly.shared.problem.ProblemResponses;
import dev.ledgerly.shared.problem.ProblemType;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The invitee's side of an invitation: the user who signs in with the email invited. */
@Tag(name = MerchantController.TAG, description = MerchantController.TAG_DESCRIPTION)
@RunsIn(AppRole.API)
@RestController
@RequestMapping("/v1/invitations")
class InvitationController {

    private final MerchantService merchants;

    InvitationController(MerchantService merchants) {
        this.merchants = merchants;
    }

    @Operation(operationId = "listMyInvitations", summary = "List my invitations", description = """
            Returns the invitations to join a merchant that are addressed to the email the caller signs in with \\
            and can still be accepted, oldest first.""")
    @ApiResponse(responseCode = "200", description = "The caller's invitations.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN})
    @GetMapping
    InvitationListResponse mine(Caller caller) {
        return new InvitationListResponse(merchants.invitationsFor(caller.userId()).stream()
                .map(InvitationResponse::from)
                .toList());
    }

    @Operation(operationId = "acceptInvitation", summary = "Accept an invitation", description = """
            Makes the caller a member of the merchant, with the role of the invitation, which is used up. To act \\
            for the merchant, call `switchMerchant` next. A caller who is a member already gets `already-member` \\
            and keeps the role they had.""")
    @ApiResponse(responseCode = "200", description = "The merchant, and the caller's role in it.")
    @ProblemResponses({
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.INVITATION_NOT_FOUND,
        ProblemType.ALREADY_MEMBER
    })
    @PostMapping("/{invitationId}/accept")
    MembershipResponse accept(
            Caller caller, @Parameter(description = "The invitation's id.") @PathVariable UUID invitationId) {
        return switch (merchants.accept(caller.userId(), invitationId)) {
            case AcceptResult.Accepted accepted -> MembershipResponse.from(accepted.membership());
            case AcceptResult.NotFound notFound ->
                throw new ProblemException(
                        ProblemType.INVITATION_NOT_FOUND, "You have no pending invitation " + invitationId);
            case AcceptResult.AlreadyMember already ->
                throw new ProblemException(ProblemType.ALREADY_MEMBER, "You are a member of the merchant already");
        };
    }
}
