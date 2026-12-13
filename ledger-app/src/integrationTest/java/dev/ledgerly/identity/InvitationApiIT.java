package dev.ledgerly.identity;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static dev.ledgerly.wallet.WalletApiDriver.items;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * An owner invites an email; the user who signs in with it accepts. Inviting never tells whether the email is
 * registered.
 */
class InvitationApiIT extends AbstractIntegrationTest {

    private final RestTestClient client;
    private final JdbcClient jdbc;

    private final SignedUp owner;
    private final UUID shop;
    private final String asOwner;

    InvitationApiIT(@Autowired RestTestClient client, @Autowired JdbcClient jdbc) {
        this.client = client;
        this.jdbc = jdbc;
        this.owner = AuthDriver.signUp(client);
        this.shop = MerchantDriver.create(client, owner.token(), "Inviting Shop");
        this.asOwner = MerchantDriver.actFor(client, owner.token(), shop);
    }

    @Test
    void invitingARegisteredAndAnUnknownEmailAnswersAlike() {
        String registered = AuthDriver.signUp(client).email();
        String unknown = newEmail();

        Map<String, Object> toRegistered = invited(registered, "STAFF");
        Map<String, Object> toUnknown = invited(unknown, "STAFF");

        assertThat(toRegistered.keySet()).isEqualTo(toUnknown.keySet()).doesNotContain("userId");
        assertThat(toRegistered)
                .containsEntry("merchantId", shop.toString())
                .containsEntry("merchantName", "Inviting Shop")
                .containsEntry("email", registered)
                .containsEntry("role", "STAFF");
        assertThat(toUnknown).containsEntry("email", unknown);
        assertThat(invitationsOf(asOwner, "/v1/merchants/" + shop + "/invitations"))
                .extracting(invitation -> invitation.get("email"))
                .containsExactly(registered, unknown);
    }

    @Test
    void theInvitedUserSeesTheInvitationAndBecomesAMemberByAcceptingIt() {
        SignedUp staff = AuthDriver.signUp(client);
        String id = (String) requireNonNull(invited(staff.email(), "STAFF").get("id"));

        assertThat(invitationsOf(staff.token(), "/v1/invitations"))
                .extracting(invitation -> invitation.get("id"))
                .containsExactly(id);
        assertThat(invitationsOf(AuthDriver.register(client), "/v1/invitations"))
                .isEmpty();
        expectProblem(accept(AuthDriver.register(client), id), HttpStatus.NOT_FOUND, "invitation-not-found");

        Map<String, Object> membership =
                body(accept(staff.token(), id).expectStatus().isOk());

        assertThat(membership).containsEntry("id", shop.toString()).containsEntry("role", "STAFF");
        assertThat(roleOf(staff.userId())).isEqualTo("STAFF");
        assertThat(invitationsOf(staff.token(), "/v1/invitations")).isEmpty();
        assertThat(invitationsOf(asOwner, "/v1/merchants/" + shop + "/invitations"))
                .isEmpty();
        expectProblem(accept(staff.token(), id), HttpStatus.NOT_FOUND, "invitation-not-found");
        MerchantDriver.actFor(client, staff.token(), shop);
    }

    @Test
    void someoneWhoSignsUpLaterWithTheEmailCanAccept() {
        String email = newEmail();
        String id = (String)
                requireNonNull(invited(email.toUpperCase(Locale.ROOT), "OWNER").get("id"));
        SignedUp later = signUpAs(email);

        accept(later.token(), id).expectStatus().isOk();

        assertThat(roleOf(later.userId())).isEqualTo("OWNER");
    }

    @Test
    void anOwnerRevokesAnInvitationAndMayInviteTheEmailAgain() {
        SignedUp staff = AuthDriver.signUp(client);
        String id = (String) requireNonNull(invited(staff.email(), "OWNER").get("id"));
        expectProblem(
                MerchantDriver.invite(client, asOwner, shop, staff.email(), "STAFF"),
                HttpStatus.CONFLICT,
                "already-invited");

        revoke(asOwner, shop, id).expectStatus().isNoContent();

        expectProblem(accept(staff.token(), id), HttpStatus.NOT_FOUND, "invitation-not-found");
        expectProblem(revoke(asOwner, shop, id), HttpStatus.NOT_FOUND, "invitation-not-found");
        String again = (String) requireNonNull(invited(staff.email(), "STAFF").get("id"));
        accept(staff.token(), again).expectStatus().isOk();
        assertThat(roleOf(staff.userId())).isEqualTo("STAFF");
    }

    @Test
    void anOwnerRevokesOnlyTheInvitationsOfTheirMerchant() {
        String id = (String) requireNonNull(invited(newEmail(), "STAFF").get("id"));
        SignedUp otherOwner = AuthDriver.signUp(client);
        UUID other = MerchantDriver.create(client, otherOwner.token(), "Other Shop");

        expectProblem(
                revoke(MerchantDriver.actFor(client, otherOwner.token(), other), other, id),
                HttpStatus.NOT_FOUND,
                "invitation-not-found");
        assertThat(invitationsOf(asOwner, "/v1/merchants/" + shop + "/invitations"))
                .hasSize(1);
    }

    @Test
    void anExpiredInvitationCannotBeAcceptedAndIsReplacedByANewOne() {
        SignedUp staff = AuthDriver.signUp(client);
        String id = (String) requireNonNull(invited(staff.email(), "STAFF").get("id"));
        jdbc.sql("UPDATE merchant_invitations SET created_at = now() - interval '8 days',"
                        + " expires_at = now() - interval '1 day' WHERE id = :id")
                .param("id", UUID.fromString(id))
                .update();

        assertThat(invitationsOf(staff.token(), "/v1/invitations")).isEmpty();
        expectProblem(accept(staff.token(), id), HttpStatus.NOT_FOUND, "invitation-not-found");

        String again = (String) requireNonNull(invited(staff.email(), "STAFF").get("id"));
        accept(staff.token(), again).expectStatus().isOk();
    }

    @Test
    void aMemberWhoAcceptsKeepsTheirRole() {
        SignedUp staff = AuthDriver.signUp(client);
        String id = (String) requireNonNull(invited(staff.email(), "OWNER").get("id"));
        // Became a member in the meantime, as STAFF: there is no way through the API while the invitation is open.
        jdbc.sql("INSERT INTO memberships (merchant_id, user_id, role) VALUES (:merchant, :user, 'STAFF')")
                .param("merchant", shop)
                .param("user", staff.userId())
                .update();

        expectProblem(accept(staff.token(), id), HttpStatus.CONFLICT, "already-member");

        assertThat(roleOf(staff.userId())).isEqualTo("STAFF");
        assertThat(invitationsOf(staff.token(), "/v1/invitations")).isEmpty();
    }

    private Map<String, Object> invited(String email, String role) {
        return body(MerchantDriver.invite(client, asOwner, shop, email, role)
                .expectStatus()
                .isCreated());
    }

    private List<Map<String, Object>> invitationsOf(String token, String path) {
        return items(body(AuthDriver.withToken(client, token)
                .get()
                .uri(path)
                .exchange()
                .expectStatus()
                .isOk()));
    }

    private RestTestClient.ResponseSpec accept(String token, String invitationId) {
        return AuthDriver.withToken(client, token)
                .post()
                .uri("/v1/invitations/{id}/accept", invitationId)
                .exchange();
    }

    private RestTestClient.ResponseSpec revoke(String token, UUID merchant, String invitationId) {
        return AuthDriver.withToken(client, token)
                .delete()
                .uri("/v1/merchants/{merchant}/invitations/{id}", merchant, invitationId)
                .exchange();
    }

    private String roleOf(UUID userId) {
        return jdbc.sql("SELECT role FROM memberships WHERE merchant_id = :merchant AND user_id = :user")
                .param("merchant", shop)
                .param("user", userId)
                .query(String.class)
                .single();
    }

    private SignedUp signUpAs(String email) {
        client.post()
                .uri("/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("email", email, "password", AuthDriver.PASSWORD))
                .exchange()
                .expectStatus()
                .isAccepted();
        return new SignedUp(email, AuthDriver.login(client, email));
    }

    private static String newEmail() {
        return "invited-" + UUID.randomUUID() + "@test.ledgerly.dev";
    }
}
