package dev.ledgerly.identity.internal.web;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.Requester;
import dev.ledgerly.shared.problem.ProblemType;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Set;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.stereotype.Component;

/**
 * Tells the OpenAPI document which operations need an access token, so that generated clients send it and Swagger
 * UI offers to. Everything but signing up and in does. The endpoints for merchants' servers also take an API key.
 * Every operation that needs either can be refused with 429 by the rate limits.
 */
@Component
class OpenApiSecurity implements GlobalOpenApiCustomizer {

    private static final String BEARER = "bearerAuth";
    private static final String API_KEY = "apiKeyAuth";
    private static final String RATE_LIMITED = "429";
    private static final String RATE_LIMITED_REF = "#/components/responses/" + ProblemType.RATE_LIMITED.slug();
    private static final Set<String> OPEN_PATHS = Set.of("/v1/auth/register", "/v1/auth/login");
    private static final Set<String> FOR_API_KEYS =
            Set.of("/v1/merchants/current", "/v1/payments/{id}", "/v1/payments/{id}/refunds");

    static {
        // The caller comes from the access token, not from the request: it is no parameter of the operation.
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(Caller.class, Requester.class);
    }

    @Override
    public void customise(OpenAPI openApi) {
        openApi.getComponents()
                .addSecuritySchemes(
                        BEARER,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Access token from /v1/auth/login."))
                .addSecuritySchemes(
                        API_KEY,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("Authorization")
                                .description("A merchant's API key, sent as `ApiKey ldg_<prefix>_<secret>`."));
        openApi.getPaths().forEach((path, item) -> {
            // The same open requests as SecurityConfig.
            if (!OPEN_PATHS.contains(path)) {
                item.readOperations().forEach(operation -> {
                    operation.addSecurityItem(new SecurityRequirement().addList(BEARER));
                    // Authenticated requests are rate limited, by user or by the API key's merchant.
                    operation.getResponses().addApiResponse(RATE_LIMITED, new ApiResponse().$ref(RATE_LIMITED_REF));
                });
            }
            if (FOR_API_KEYS.contains(path)) {
                item.readOperations()
                        .forEach(operation -> operation.addSecurityItem(new SecurityRequirement().addList(API_KEY)));
            }
        });
    }
}
