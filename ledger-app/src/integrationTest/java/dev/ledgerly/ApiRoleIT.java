package dev.ledgerly;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.ratelimit.internal.web.RateLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.client.RestTestClient;

/** An instance with only the api role serves the API and runs nothing in the background. */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"ledgerly.roles=api", "ledgerly.outbox.relay.enabled=false"})
@AutoConfigureRestTestClient
@Import(TestcontainersConfiguration.class)
class ApiRoleIT {

    @Autowired
    ApplicationContext context;

    @Autowired
    RestTestClient client;

    @Test
    void hasTheControllersAndNoListenerOrScheduledTask() {
        assertThat(RoleBeans.controllers(context))
                .containsExactly(
                        "ApiKeyController",
                        "AuthController",
                        "DepositController",
                        "InvitationController",
                        "MerchantController",
                        "PaymentController",
                        "RootRedirectController",
                        "TransferController",
                        "WalletController");
        assertThat(context.getBeansOfType(RateLimitFilter.class)).hasSize(1);
        assertThat(RoleBeans.kafkaListeners(context)).isZero();
        assertThat(RoleBeans.scheduledTasks(context)).isEmpty();
    }

    @Test
    void servesTheApiDocument() {
        client.get().uri("/v3/api-docs").exchange().expectStatus().isOk();
    }
}
