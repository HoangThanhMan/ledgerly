package dev.ledgerly.identity;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static dev.ledgerly.wallet.WalletApiDriver.items;
import static dev.ledgerly.wallet.WalletApiDriver.rawBody;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/** API keys: what a merchant's servers sign their requests with. */
@ExtendWith(OutputCaptureExtension.class)
class ApiKeyIT extends AbstractIntegrationTest {

    private static final String KEY_FORMAT = "^ldg_[a-z0-9]{8}_[A-Za-z0-9_-]{43}$";

    private final RestTestClient client;
    private final SignedUp owner;
    private final UUID shop;
    private final RestTestClient asOwner;

    ApiKeyIT(@Autowired RestTestClient client) {
        this.client = client;
        this.owner = AuthDriver.signUp(client);
        this.shop = MerchantDriver.create(client, owner.token(), "Shop");
        this.asOwner = AuthDriver.withToken(client, MerchantDriver.actFor(client, owner.token(), shop));
    }

    @Test
    void theKeyIsShownOnceAndListedWithoutItsSecret(CapturedOutput output) {
        Map<String, Object> created = createKey(asOwner, shop, List.of("payments:read"));
        String key = (String) requireNonNull(created.get("key"));
        String secret = key.substring(key.lastIndexOf('_') + 1);

        assertThat(key).matches(KEY_FORMAT);
        assertThat(created)
                .containsEntry("name", "server")
                .containsEntry("prefix", key.substring(4, 12))
                .containsEntry("scopes", List.of("payments:read"));
        String list = rawBody(asOwner.get()
                .uri("/v1/merchants/{id}/api-keys", shop)
                .exchange()
                .expectStatus()
                .isOk());
        assertThat(list).contains((String) created.get("id")).doesNotContain(secret);
        withKey(key)
                .get()
                .uri("/v1/merchants/current")
                .exchange()
                .expectStatus()
                .isOk();
        assertThat(output.getAll()).doesNotContain(secret);
    }

    @Test
    void aKeyActsForItsMerchant() {
        String key = (String) requireNonNull(
                createKey(asOwner, shop, List.of("payments:read")).get("key"));

        Map<String, Object> merchant = body(withKey(key)
                .get()
                .uri("/v1/merchants/current")
                .exchange()
                .expectStatus()
                .isOk());
        Map<String, Object> sameWithToken = body(asOwner.get()
                .uri("/v1/merchants/current")
                .exchange()
                .expectStatus()
                .isOk());

        assertThat(merchant).containsEntry("id", shop.toString()).containsEntry("name", "Shop");
        assertThat(sameWithToken).isEqualTo(merchant);
        expectProblem(
                AuthDriver.withToken(client, owner.token())
                        .get()
                        .uri("/v1/merchants/current")
                        .exchange(),
                HttpStatus.FORBIDDEN,
                "wrong-merchant");
    }

    @Test
    void aRevokedKeyIsRefusedAtOnce() {
        Map<String, Object> created = createKey(asOwner, shop, List.of("payments:read"));
        String key = (String) requireNonNull(created.get("key"));
        withKey(key)
                .get()
                .uri("/v1/merchants/current")
                .exchange()
                .expectStatus()
                .isOk();

        asOwner.delete()
                .uri("/v1/merchants/{id}/api-keys/{key}", shop, created.get("id"))
                .exchange()
                .expectStatus()
                .isNoContent();

        expectProblem(
                withKey(key).get().uri("/v1/merchants/current").exchange(), HttpStatus.UNAUTHORIZED, "unauthenticated");
        Map<String, Object> listed = items(body(asOwner.get()
                        .uri("/v1/merchants/{id}/api-keys", shop)
                        .exchange()
                        .expectStatus()
                        .isOk()))
                .getFirst();
        assertThat(listed.get("revokedAt")).isNotNull();
    }

    @Test
    void aWrongSecretAnUnknownKeyAndAMalformedOneGetTheSameAnswer() {
        String key = (String) requireNonNull(
                createKey(asOwner, shop, List.of("payments:read")).get("key"));
        String wrongSecret = key.substring(0, 13) + "A".repeat(43);
        String unknownPrefix = "ldg_zzzzzzzz_" + key.substring(13);

        List<Map<String, Object>> answers = List.of(wrongSecret, unknownPrefix, "ldg_short").stream()
                .map(candidate -> body(withKey(candidate)
                        .get()
                        .uri("/v1/merchants/current")
                        .exchange()
                        .expectStatus()
                        .isUnauthorized()))
                .toList();

        assertThat(answers).allSatisfy(answer -> assertThat(answer).isEqualTo(answers.getFirst()));
        assertThat(answers.getFirst()).containsEntry("type", "/problems/unauthenticated");
    }

    @Test
    void aKeyReachesOnlyTheEndpointsMeantForKeys() {
        String key = (String) requireNonNull(
                createKey(asOwner, shop, List.of("payments:read")).get("key"));

        expectProblem(withKey(key).get().uri("/v1/wallets").exchange(), HttpStatus.FORBIDDEN, "forbidden");
        expectProblem(
                withKey(key).get().uri("/v1/merchants/{id}/api-keys", shop).exchange(),
                HttpStatus.FORBIDDEN,
                "forbidden");
    }

    @Test
    void scopesMustBeKnown() {
        expectProblem(
                asOwner.post()
                        .uri("/v1/merchants/{id}/api-keys", shop)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("name", "server", "scopes", List.of("everything")))
                        .exchange(),
                HttpStatus.BAD_REQUEST,
                "validation-error");
    }

    @Test
    void theKeysOfAnotherMerchantCannotBeSeenOrRevoked() {
        SignedUp other = AuthDriver.signUp(client);
        UUID otherShop = MerchantDriver.create(client, other.token(), "Other");
        RestTestClient asOther = AuthDriver.withToken(client, MerchantDriver.actFor(client, other.token(), otherShop));
        String otherKeyId = (String) requireNonNull(
                createKey(asOther, otherShop, List.of("payments:read")).get("id"));

        expectProblem(
                asOwner.delete()
                        .uri("/v1/merchants/{id}/api-keys/{key}", shop, otherKeyId)
                        .exchange(),
                HttpStatus.NOT_FOUND,
                "api-key-not-found");
        assertThat(rawBody(asOwner.get()
                        .uri("/v1/merchants/{id}/api-keys", shop)
                        .exchange()
                        .expectStatus()
                        .isOk()))
                .doesNotContain(otherKeyId);
    }

    private static Map<String, Object> createKey(RestTestClient as, UUID merchant, List<String> scopes) {
        return body(as.post()
                .uri("/v1/merchants/{id}/api-keys", merchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", "server", "scopes", scopes))
                .exchange()
                .expectStatus()
                .isCreated());
    }

    private RestTestClient withKey(String key) {
        return client.mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + key)
                .build();
    }
}
