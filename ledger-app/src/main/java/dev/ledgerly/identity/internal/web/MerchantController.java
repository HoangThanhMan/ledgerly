package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.Role;
import dev.ledgerly.identity.internal.application.JwtIssuer;
import dev.ledgerly.identity.internal.application.MerchantService;
import dev.ledgerly.identity.internal.application.MerchantService.AddMemberResult;
import dev.ledgerly.identity.internal.web.MerchantResponses.MemberListResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.MemberResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.MembershipListResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.MembershipResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.MerchantResponse;
import dev.ledgerly.shared.problem.ProblemException;
import dev.ledgerly.shared.problem.ProblemResponses;
import dev.ledgerly.shared.problem.ProblemType;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Merchants", description = "Create merchants, act for them, and manage their members.")
@RunsIn(AppRole.API)
@RestController
@RequestMapping("/v1/merchants")
class MerchantController {

    private final MerchantService merchants;

    MerchantController(MerchantService merchants) {
        this.merchants = merchants;
    }

    @Operation(operationId = "createMerchant", summary = "Create a merchant", description = """
            Creates a merchant on the FREE plan with the caller as its OWNER, and opens its payout account in VND. \
            To act for it, call `switchMerchant` next.""")
    @ApiResponse(responseCode = "201", description = "The merchant was created.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN})
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    MembershipResponse create(Caller caller, @Valid @RequestBody MerchantRequests.CreateMerchant request) {
        return MembershipResponse.from(merchants.create(caller.userId(), request.name()));
    }

    @Operation(operationId = "listMerchants", summary = "List my merchants", description = """
            Returns the merchants the caller is a member of, with their role in each.""")
    @ApiResponse(responseCode = "200", description = "The caller's merchants.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN})
    @GetMapping
    MembershipListResponse list(Caller caller) {
        return new MembershipListResponse(merchants.membershipsOf(caller.userId()).stream()
                .map(MembershipResponse::from)
                .toList());
    }

    @Operation(operationId = "currentMerchant", summary = "The merchant I act for", description = """
            Returns the merchant the request acts for: the merchant of the API key, or the one the access token \
            was switched to. A token that acts for no merchant gets `wrong-merchant`.""")
    @ApiResponse(responseCode = "200", description = "The merchant.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.WRONG_MERCHANT})
    @GetMapping("/current")
    MerchantResponse current(Authentication authentication) {
        UUID merchantId = switch (authentication) {
            case ApiKeyAuthentication key -> key.holder().merchantId();
            case JwtAuthenticationToken token
            when token.getToken().hasClaim(JwtIssuer.MERCHANT_CLAIM) ->
                UUID.fromString(token.getToken().getClaimAsString(JwtIssuer.MERCHANT_CLAIM));
            default -> throw wrongMerchant();
        };
        return merchants.find(merchantId).map(MerchantResponse::from).orElseThrow(MerchantController::notFound);
    }

    @Operation(operationId = "getMerchant", summary = "Get a merchant", description = """
            Returns the merchant. Needs a token that acts for it, with any role.""")
    @ApiResponse(responseCode = "200", description = "The merchant.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.WRONG_MERCHANT})
    @GetMapping("/{merchantId}")
    MerchantResponse get(Caller caller, @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId) {
        requireActingFor(caller, merchantId, MemberRole.values());
        return merchants.find(merchantId).map(MerchantResponse::from).orElseThrow(MerchantController::notFound);
    }

    @Operation(operationId = "listMembers", summary = "List the members", description = """
            Returns the members of the merchant, oldest first. Needs a token that acts for it, with any role.""")
    @ApiResponse(responseCode = "200", description = "The members.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.WRONG_MERCHANT})
    @GetMapping("/{merchantId}/members")
    MemberListResponse members(
            Caller caller, @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId) {
        requireActingFor(caller, merchantId, MemberRole.values());
        return new MemberListResponse(
                merchants.members(merchantId).stream().map(MemberResponse::from).toList());
    }

    @Operation(operationId = "addMember", summary = "Add a member", description = """
            Adds a registered user to the merchant with the given role. Needs a token that acts for the merchant \
            as OWNER.""")
    @ApiResponse(responseCode = "201", description = "The user is a member now.")
    @ProblemResponses({
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.WRONG_MERCHANT,
        ProblemType.UNKNOWN_USER,
        ProblemType.ALREADY_MEMBER
    })
    @PostMapping("/{merchantId}/members")
    @ResponseStatus(HttpStatus.CREATED)
    MemberResponse addMember(
            Caller caller,
            @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId,
            @Valid @RequestBody MerchantRequests.AddMember request) {
        requireActingFor(caller, merchantId, MemberRole.OWNER);
        return switch (merchants.addMember(merchantId, request.email(), request.role())) {
            case AddMemberResult.Added added -> MemberResponse.from(added.member());
            case AddMemberResult.UnknownUser unknown ->
                throw new ProblemException(ProblemType.UNKNOWN_USER, "No user has email " + request.email());
            case AddMemberResult.AlreadyMember already ->
                throw new ProblemException(
                        ProblemType.ALREADY_MEMBER, "The user with email " + request.email() + " is a member");
        };
    }

    @Operation(operationId = "removeMember", summary = "Remove a member", description = """
            Removes the user from the merchant. The last OWNER cannot be removed. The removed user keeps acting \
            for the merchant until their token expires. Needs a token that acts for the merchant as OWNER.""")
    @ApiResponse(responseCode = "204", description = "The user is no longer a member.")
    @ProblemResponses({
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.WRONG_MERCHANT,
        ProblemType.MEMBER_NOT_FOUND,
        ProblemType.LAST_OWNER
    })
    @DeleteMapping("/{merchantId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeMember(
            Caller caller,
            @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId,
            @Parameter(description = "The member's user id.") @PathVariable UUID userId) {
        requireActingFor(caller, merchantId, MemberRole.OWNER);
        switch (merchants.removeMember(merchantId, userId)) {
            case REMOVED -> {}
            case NOT_A_MEMBER ->
                throw new ProblemException(ProblemType.MEMBER_NOT_FOUND, "The user is not a member of the merchant");
            case LAST_OWNER ->
                throw new ProblemException(ProblemType.LAST_OWNER, "The merchant must keep at least one OWNER");
        }
    }

    @Operation(operationId = "changePlan", summary = "Change the plan", description = """
            Puts the merchant on another plan. Only an operator may.""")
    @ApiResponse(responseCode = "200", description = "The merchant on its new plan.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.MERCHANT_NOT_FOUND})
    @PutMapping("/{merchantId}/plan")
    MerchantResponse changePlan(
            Caller caller,
            @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId,
            @Valid @RequestBody MerchantRequests.ChangePlan request) {
        if (caller.role() != Role.OPS) {
            throw new ProblemException(ProblemType.FORBIDDEN, "Only an operator may change the plan");
        }
        return merchants
                .changePlan(merchantId, request.plan())
                .map(MerchantResponse::from)
                .orElseThrow(MerchantController::notFound);
    }

    /**
     * Refuses a token that does not act for the merchant with {@code wrong-merchant}, and one that acts for it with
     * another role with {@code forbidden}.
     */
    static void requireActingFor(Caller caller, UUID merchantId, MemberRole... roles) {
        Caller.Acting acting = caller.acting();
        if (acting == null || !acting.merchantId().equals(merchantId)) {
            throw wrongMerchant();
        }
        if (!caller.actsFor(merchantId, roles)) {
            throw new ProblemException(
                    ProblemType.FORBIDDEN, "Your role in the merchant, " + acting.role() + ", may not do this");
        }
    }

    private static ProblemException wrongMerchant() {
        return new ProblemException(
                ProblemType.WRONG_MERCHANT, "This request does not act for the merchant: call switchMerchant first");
    }

    private static ProblemException notFound() {
        return new ProblemException(ProblemType.MERCHANT_NOT_FOUND, "No merchant has this id");
    }
}
