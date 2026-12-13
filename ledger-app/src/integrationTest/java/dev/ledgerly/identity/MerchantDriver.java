package dev.ledgerly.identity;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static java.util.Objects.requireNonNull;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Merchants, their members and their tokens, set up through the API as a client would. */
public final class MerchantDriver {

    private MerchantDriver() {}

    /** Creates a merchant whose owner is the user of {@code token}, and returns its id. */
    public static UUID create(RestTestClient client, String token, String name) {
        Map<String, Object> merchant = body(AuthDriver.withToken(client, token)
                .post()
                .uri("/v1/merchants")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", name))
                .exchange()
                .expectStatus()
                .isCreated());
        return UUID.fromString((String) requireNonNull(merchant.get("id")));
    }

    /** A token of the same user that acts for the merchant. */
    public static String actFor(RestTestClient client, String token, UUID merchant) {
        Map<String, Object> switched = body(AuthDriver.withToken(client, token)
                .post()
                .uri("/v1/auth/switch-merchant")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("merchantId", merchant.toString()))
                .exchange()
                .expectStatus()
                .isOk());
        return (String) requireNonNull(switched.get("accessToken"));
    }

    /**
     * Makes a user of {@link AuthDriver#signUp} a member of the merchant: its owner, whose token acts for it, invites
     * the user's email, and the user accepts.
     */
    public static void addMember(RestTestClient client, String ownerToken, UUID merchant, String email, String role) {
        Map<String, Object> invitation = body(
                invite(client, ownerToken, merchant, email, role).expectStatus().isCreated());
        AuthDriver.withToken(client, AuthDriver.login(client, email))
                .post()
                .uri("/v1/invitations/{id}/accept", requireNonNull(invitation.get("id")))
                .exchange()
                .expectStatus()
                .isOk();
    }

    /** Invites an email to the merchant, as its owner, whose token acts for it. */
    public static RestTestClient.ResponseSpec invite(
            RestTestClient client, String ownerToken, UUID merchant, String email, String role) {
        return AuthDriver.withToken(client, ownerToken)
                .post()
                .uri("/v1/merchants/{id}/invitations", merchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("email", email, "role", role))
                .exchange();
    }

    /** Makes a user a platform operator. There is no API for it. The user signs in again to get a token that says so. */
    public static void makeOps(JdbcClient jdbc, UUID userId) {
        jdbc.sql("UPDATE users SET role = 'OPS' WHERE id = :id")
                .param("id", userId)
                .update();
    }
}
