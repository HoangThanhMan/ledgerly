package dev.ledgerly.identity.internal.web;

import static dev.ledgerly.identity.internal.web.MerchantController.requireActingFor;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.internal.application.ApiKeyService;
import dev.ledgerly.identity.internal.web.MerchantResponses.ApiKeyListResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.ApiKeyResponse;
import dev.ledgerly.identity.internal.web.MerchantResponses.CreatedApiKeyResponse;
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
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "API keys", description = "Keys a merchant's servers call the API with. Only an OWNER manages them.")
@RunsIn(AppRole.API)
@RestController
@RequestMapping("/v1/merchants/{merchantId}/api-keys")
class ApiKeyController {

    private final ApiKeyService keys;

    ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    @Operation(operationId = "createApiKey", summary = "Create an API key", description = """
            Creates a key of the merchant with the given scopes: payments:read, payments:write. The answer holds \
            the whole key, which is not stored and cannot be shown again. Needs a token that acts for the merchant \
            as OWNER.""")
    @ApiResponse(responseCode = "201", description = "The key was created.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.WRONG_MERCHANT})
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CreatedApiKeyResponse create(
            Caller caller,
            @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId,
            @Valid @RequestBody MerchantRequests.CreateApiKey request) {
        requireActingFor(caller, merchantId, MemberRole.OWNER);
        List<String> unknown = request.scopes().stream()
                .filter(scope -> !ApiKeyService.SCOPES.contains(scope))
                .toList();
        if (!unknown.isEmpty()) {
            throw new ProblemException(ProblemType.VALIDATION_ERROR, "scopes: unknown scope " + unknown.getFirst());
        }
        List<String> scopes = request.scopes().stream().distinct().sorted().toList();
        return CreatedApiKeyResponse.from(keys.create(merchantId, request.name(), scopes, caller.userId()));
    }

    @Operation(operationId = "listApiKeys", summary = "List the API keys", description = """
            Returns the keys of the merchant, revoked ones included, without their secrets. Needs a token that acts \
            for the merchant as OWNER.""")
    @ApiResponse(responseCode = "200", description = "The keys.")
    @ProblemResponses({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.WRONG_MERCHANT})
    @GetMapping
    ApiKeyListResponse list(
            Caller caller, @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId) {
        requireActingFor(caller, merchantId, MemberRole.OWNER);
        return new ApiKeyListResponse(
                keys.list(merchantId).stream().map(ApiKeyResponse::from).toList());
    }

    @Operation(operationId = "revokeApiKey", summary = "Revoke an API key", description = """
            Revokes the key: requests with it are refused from now on. Revoking a revoked key changes nothing. \
            Needs a token that acts for the merchant as OWNER.""")
    @ApiResponse(responseCode = "204", description = "The key is revoked.")
    @ProblemResponses({
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.WRONG_MERCHANT,
        ProblemType.API_KEY_NOT_FOUND
    })
    @DeleteMapping("/{keyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(
            Caller caller,
            @Parameter(description = "The merchant's id.") @PathVariable UUID merchantId,
            @Parameter(description = "The key's id.") @PathVariable UUID keyId) {
        requireActingFor(caller, merchantId, MemberRole.OWNER);
        if (keys.revoke(merchantId, keyId).isEmpty()) {
            throw new ProblemException(ProblemType.API_KEY_NOT_FOUND, "The merchant has no API key with this id");
        }
    }
}
