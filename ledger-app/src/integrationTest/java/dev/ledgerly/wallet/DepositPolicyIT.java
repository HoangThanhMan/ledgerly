package dev.ledgerly.wallet;

import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import dev.ledgerly.identity.MerchantDriver;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Where the money is real, a deposit creates money from nothing, so only operators may make one. Development and the
 * demo let customers deposit into their own wallets as well; the other tests run that way.
 */
@TestPropertySource(properties = "ledgerly.deposits.self-service=false")
class DepositPolicyIT extends AbstractIntegrationTest {

    private final WalletApiDriver customer;
    private final WalletApiDriver operator;

    DepositPolicyIT(@Autowired RestTestClient client, @Autowired JdbcClient jdbc) {
        this.customer = new WalletApiDriver(AuthDriver.signedIn(client));
        SignedUp ops = AuthDriver.signUp(client);
        MerchantDriver.makeOps(jdbc, ops.userId());
        this.operator = new WalletApiDriver(AuthDriver.withToken(client, AuthDriver.login(client, ops.email())));
    }

    @Test
    void customerMayNotDepositEvenIntoTheirOwnWallet() {
        UUID wallet = customer.openWallet();

        expectProblem(customer.deposit(wallet, "1000", "VND"), HttpStatus.FORBIDDEN, "forbidden");

        assertThat(customer.balanceOf(wallet)).isEqualTo("0");
    }

    @Test
    void operatorDepositsIntoACustomersWallet() {
        UUID wallet = customer.openWallet();

        operator.deposit(wallet, "1000", "VND").expectStatus().isCreated();

        assertThat(customer.balanceOf(wallet)).isEqualTo("1000");
    }

    @Test
    void operatorDepositIntoAWalletThatDoesNotExistIsNotFound() {
        expectProblem(operator.deposit(UUID.randomUUID(), "1000", "VND"), HttpStatus.NOT_FOUND, "wallet-not-found");
    }
}
