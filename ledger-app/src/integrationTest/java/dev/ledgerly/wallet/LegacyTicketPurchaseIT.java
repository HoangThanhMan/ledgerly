package dev.ledgerly.wallet;

import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Wallets that bought or sold tickets before ticket sales were removed still have those purchases in their ledger.
 * Their history must read as before.
 */
class LegacyTicketPurchaseIT extends AbstractIntegrationTest {

    private static final long PRICE = 200;

    private final RestTestClient client;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    LegacyTicketPurchaseIT(
            @Autowired RestTestClient client, @Autowired JdbcClient jdbc, @Autowired TransactionTemplate transactions) {
        this.client = client;
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Test
    void historyWithAnOldTicketPurchaseIsReadable() {
        RestTestClient buyer = AuthDriver.signedIn(client);
        WalletApiDriver buyerApi = new WalletApiDriver(buyer);
        UUID buyerWallet = buyerApi.openWalletWith(1_000);
        UUID sellerWallet = new WalletApiDriver(AuthDriver.signedIn(client)).openWallet();

        UUID purchase = writeTicketPurchase(buyerWallet, sellerWallet);

        assertThat(buyerApi.entriesOf(buyerWallet))
                .extracting(entry -> entry.get("transactionId"), entry -> entry.get("amount"))
                .contains(tuple(purchase.toString(), "-" + PRICE));
        assertThat(buyerApi.balanceOf(buyerWallet)).isEqualTo(Long.toString(1_000 - PRICE));
        expectProblem(
                buyer.get().uri("/v1/transfers/{id}", purchase).exchange(), HttpStatus.NOT_FOUND, "transfer-not-found");
    }

    /** As the ticket sales wrote it: one transaction, one entry out of the buyer's wallet and one into the seller's. */
    private UUID writeTicketPurchase(UUID buyerWallet, UUID sellerWallet) {
        return requireNonNull(transactions.execute(status -> {
            UUID purchase = jdbc.sql("INSERT INTO ledger_transactions (type) VALUES ('TICKET_PURCHASE') RETURNING id")
                    .query(UUID.class)
                    .single();
            move(purchase, buyerWallet, -PRICE);
            move(purchase, sellerWallet, PRICE);
            return purchase;
        }));
    }

    private void move(UUID transaction, UUID wallet, long amount) {
        long balance = jdbc.sql("UPDATE accounts SET balance = balance + :amount WHERE id = :id RETURNING balance")
                .params(Map.of("amount", amount, "id", wallet))
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO entries (transaction_id, account_id, amount, balance_after)"
                        + " VALUES (:transaction, :wallet, :amount, :balance)")
                .params(Map.of("transaction", transaction, "wallet", wallet, "amount", amount, "balance", balance))
                .update();
    }
}
