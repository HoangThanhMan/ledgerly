package dev.ledgerly.identity;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static dev.ledgerly.wallet.WalletApiDriver.items;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.SignedJWT;
import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import java.text.ParseException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Merchants, their members, and tokens that act for one merchant. */
class MerchantApiIT extends AbstractIntegrationTest {

    private final RestTestClient client;
    private final JdbcClient jdbc;

    MerchantApiIT(@Autowired RestTestClient client, @Autowired JdbcClient jdbc) {
        this.client = client;
        this.jdbc = jdbc;
    }

    @Test
    void theCreatorOwnsTheNewMerchantWhichHasAnEmptyPayoutAccount() {
        String token = AuthDriver.register(client);

        Map<String, Object> merchant = body(as(token)
                .post()
                .uri("/v1/merchants")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", "Phở 24"))
                .exchange()
                .expectStatus()
                .isCreated());

        assertThat(merchant)
                .containsEntry("name", "Phở 24")
                .containsEntry("plan", "FREE")
                .containsEntry("role", "OWNER")
                .containsKeys("id", "payoutAccountId", "createdAt");
        assertThat(jdbc.sql("SELECT type || ' ' || balance || ' ' || currency FROM accounts WHERE id = :id")
                        .param("id", UUID.fromString((String) merchant.get("payoutAccountId")))
                        .query(String.class)
                        .single())
                .isEqualTo("MERCHANT_PAYOUT 0 VND");
    }

    @Test
    void aUserSeesTheMerchantsTheyAreAMemberOfWithTheirRole() {
        SignedUp owner = AuthDriver.signUp(client);
        SignedUp staff = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");
        MerchantDriver.create(client, owner.token(), "Other shop");
        MerchantDriver.addMember(
                client, MerchantDriver.actFor(client, owner.token(), shop), shop, staff.email(), "STAFF");

        Map<String, Object> page = body(as(staff.token())
                .get()
                .uri("/v1/merchants")
                .exchange()
                .expectStatus()
                .isOk());

        assertThat(items(page))
                .hasSize(1)
                .first()
                .satisfies(merchant -> assertThat(merchant)
                        .containsEntry("id", shop.toString())
                        .containsEntry("role", "STAFF"));
    }

    @Test
    void switchingGivesATokenThatNamesTheMerchantAndTheRoleInIt() throws ParseException {
        SignedUp owner = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");

        String token = MerchantDriver.actFor(client, owner.token(), shop);

        var claims = SignedJWT.parse(token).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(owner.userId().toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("CUSTOMER");
        assertThat(claims.getStringClaim("mid")).isEqualTo(shop.toString());
        assertThat(claims.getStringClaim("mrole")).isEqualTo("OWNER");
    }

    @Test
    void onlyAMemberCanSwitchToAMerchantAndOthersCannotTellItExists() {
        UUID shop = MerchantDriver.create(client, AuthDriver.register(client), "Shop");
        String stranger = AuthDriver.register(client);

        Map<String, Object> notMember = switchTo(stranger, shop, HttpStatus.NOT_FOUND, "merchant-not-found");
        Map<String, Object> missing = switchTo(stranger, UUID.randomUUID(), HttpStatus.NOT_FOUND, "merchant-not-found");

        assertThat(notMember).isEqualTo(missing);
    }

    @Test
    void aTokenForOneMerchantDoesNotWorkForAnother() {
        SignedUp owner = AuthDriver.signUp(client);
        UUID first = MerchantDriver.create(client, owner.token(), "First");
        UUID second = MerchantDriver.create(client, owner.token(), "Second");
        String forFirst = MerchantDriver.actFor(client, owner.token(), first);

        expectProblem(
                as(forFirst).get().uri("/v1/merchants/{id}/members", second).exchange(),
                HttpStatus.FORBIDDEN,
                "wrong-merchant");
        expectProblem(
                as(owner.token()).get().uri("/v1/merchants/{id}/members", first).exchange(),
                HttpStatus.FORBIDDEN,
                "wrong-merchant");
        as(forFirst)
                .get()
                .uri("/v1/merchants/{id}/members", first)
                .exchange()
                .expectStatus()
                .isOk();
    }

    @Test
    void ownersManageMembersAndTheLastOwnerStays() {
        SignedUp owner = AuthDriver.signUp(client);
        SignedUp staff = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");
        String asOwner = MerchantDriver.actFor(client, owner.token(), shop);

        MerchantDriver.addMember(client, asOwner, shop, staff.email(), "STAFF");
        expectProblem(addMember(asOwner, shop, staff.email(), "STAFF"), HttpStatus.CONFLICT, "already-member");
        expectProblem(
                addMember(asOwner, shop, "nobody-" + UUID.randomUUID() + "@test.ledgerly.dev", "STAFF"),
                HttpStatus.UNPROCESSABLE_CONTENT,
                "unknown-user");
        Map<String, Object> members = body(as(asOwner)
                .get()
                .uri("/v1/merchants/{id}/members", shop)
                .exchange()
                .expectStatus()
                .isOk());
        assertThat(items(members))
                .extracting(member -> member.get("email") + " " + member.get("role"))
                .containsExactlyInAnyOrder(owner.email() + " OWNER", staff.email() + " STAFF");

        expectProblem(
                as(asOwner)
                        .delete()
                        .uri("/v1/merchants/{id}/members/{user}", shop, owner.userId())
                        .exchange(),
                HttpStatus.CONFLICT,
                "last-owner");
        as(asOwner)
                .delete()
                .uri("/v1/merchants/{id}/members/{user}", shop, staff.userId())
                .exchange()
                .expectStatus()
                .isNoContent();

        // The token staff already had keeps working until it expires. They cannot get another one.
        switchTo(staff.token(), shop, HttpStatus.NOT_FOUND, "merchant-not-found");
    }

    @Test
    void onlyAnOperatorChangesThePlan() {
        SignedUp owner = AuthDriver.signUp(client);
        SignedUp operator = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");
        MerchantDriver.makeOps(jdbc, operator.userId());
        String asOperator = AuthDriver.login(client, operator.email());

        expectProblem(
                changePlan(MerchantDriver.actFor(client, owner.token(), shop), shop, "PRO"),
                HttpStatus.FORBIDDEN,
                "forbidden");
        Map<String, Object> merchant =
                body(changePlan(asOperator, shop, "PRO").expectStatus().isOk());

        assertThat(merchant).containsEntry("plan", "PRO");
        expectProblem(changePlan(asOperator, UUID.randomUUID(), "PRO"), HttpStatus.NOT_FOUND, "merchant-not-found");
    }

    /**
     * Who may do what to a merchant, with a token that acts for it. Staff may look; only owners change anything;
     * operators change only the plan, and need no token for the merchant to do it.
     */
    @Test
    void roleMatrix() {
        SignedUp owner = AuthDriver.signUp(client);
        SignedUp staff = AuthDriver.signUp(client);
        SignedUp operator = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");
        String asOwner = MerchantDriver.actFor(client, owner.token(), shop);
        MerchantDriver.addMember(client, asOwner, shop, staff.email(), "STAFF");
        String asStaff = MerchantDriver.actFor(client, staff.token(), shop);
        MerchantDriver.makeOps(jdbc, operator.userId());
        String asOperator = AuthDriver.login(client, operator.email());

        record Case(String what, String token, int expected) {}
        var cases = new java.util.ArrayList<Case>();
        for (var who : Map.of("owner", asOwner, "staff", asStaff, "operator", asOperator)
                .entrySet()) {
            boolean isOwner = who.getKey().equals("owner");
            boolean isStaff = who.getKey().equals("staff");
            boolean member = isOwner || isStaff;
            cases.add(new Case(who.getKey() + " reads the merchant", who.getValue(), member ? 200 : 403));
            cases.add(new Case(who.getKey() + " lists members", who.getValue(), member ? 200 : 403));
            cases.add(new Case(who.getKey() + " adds a member", who.getValue(), isOwner ? 201 : 403));
            cases.add(new Case(who.getKey() + " lists API keys", who.getValue(), isOwner ? 200 : 403));
            cases.add(new Case(who.getKey() + " changes the plan", who.getValue(), isOwner || isStaff ? 403 : 200));
        }

        for (Case c : cases) {
            int status = switch (c.what().substring(c.what().indexOf(' ') + 1)) {
                case "reads the merchant" ->
                    status(as(c.token()).get().uri("/v1/merchants/{id}", shop).exchange());
                case "lists members" ->
                    status(as(c.token())
                            .get()
                            .uri("/v1/merchants/{id}/members", shop)
                            .exchange());
                case "adds a member" ->
                    status(addMember(c.token(), shop, AuthDriver.signUp(client).email(), "STAFF"));
                case "lists API keys" ->
                    status(as(c.token())
                            .get()
                            .uri("/v1/merchants/{id}/api-keys", shop)
                            .exchange());
                case "changes the plan" -> status(changePlan(c.token(), shop, "FREE"));
                default -> throw new IllegalStateException(c.what());
            };
            assertThat(status).as(c.what()).isEqualTo(c.expected());
        }
    }

    private RestTestClient as(String token) {
        return AuthDriver.withToken(client, token);
    }

    private Map<String, Object> switchTo(String token, UUID merchant, HttpStatus status, String type) {
        Map<String, Object> problem = body(as(token)
                .post()
                .uri("/v1/auth/switch-merchant")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("merchantId", merchant.toString()))
                .exchange()
                .expectStatus()
                .isEqualTo(status));
        assertThat(problem).containsEntry("type", "/problems/" + type);
        return problem;
    }

    private RestTestClient.ResponseSpec addMember(String token, UUID merchant, String email, String role) {
        return as(token)
                .post()
                .uri("/v1/merchants/{id}/members", merchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("email", email, "role", role))
                .exchange();
    }

    private RestTestClient.ResponseSpec changePlan(String token, UUID merchant, String plan) {
        return as(token)
                .put()
                .uri("/v1/merchants/{id}/plan", merchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("plan", plan))
                .exchange();
    }

    private static int status(RestTestClient.ResponseSpec response) {
        return response.returnResult(String.class).getStatus().value();
    }
}
