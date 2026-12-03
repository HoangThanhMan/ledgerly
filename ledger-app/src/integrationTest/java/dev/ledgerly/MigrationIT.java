package dev.ledgerly;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.ledger.InvariantChecker;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Runs the migrations the way an upgrade does: on a database of its own, created for the test, so that what it
 * finds there was written by the migrations and by nothing else.
 */
class MigrationIT {

    private static final List<String> TICKET_TABLES = List.of("ticket_orders", "ticket_classes", "events");

    @BeforeAll
    static void startPostgres() {
        // Started by the first Spring context otherwise; this test may run before any.
        TestcontainersConfiguration.POSTGRES.start();
    }

    @Test
    void migratesAnEmptyDatabase() {
        DataSource database = newDatabase();

        migrate(database, null);

        JdbcClient jdbc = JdbcClient.create(database);
        for (String table : TICKET_TABLES) {
            assertThat(jdbc.sql("SELECT to_regclass(:table)::text")
                            .param("table", table)
                            .query(String.class)
                            .optional())
                    .as(table)
                    .isEmpty();
        }
    }

    /** A database that sold tickets before the upgrade, with a ticket event still waiting for the relay. */
    @Test
    void migratesADatabaseWithTicketSales() {
        DataSource database = newDatabase();
        migrate(database, "7");
        JdbcClient jdbc = JdbcClient.create(database);
        Sales sales = Sales.write(jdbc);

        migrate(database, null);

        assertThat(jdbc.sql("SELECT DISTINCT role FROM users")
                        .query(String.class)
                        .list())
                .containsExactly("CUSTOMER");
        assertThat(jdbc.sql("SELECT id FROM outbox_events").query(UUID.class).list())
                .containsExactlyInAnyOrder(sales.publishedTicketEvent(), sales.pendingTransferEvent());
        assertThat(jdbc.sql("SELECT count(*) FROM ledger_transactions WHERE type = 'TICKET_PURCHASE'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(new InvariantChecker(jdbc).violations()).isEmpty();
    }

    private static void migrate(DataSource database, @Nullable String target) {
        var configuration = Flyway.configure().dataSource(database).locations("classpath:db/migration");
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static DataSource newDatabase() {
        var postgres = TestcontainersConfiguration.POSTGRES;
        String name = "migration_" + UUID.randomUUID().toString().replace("-", "");
        JdbcClient.create(new DriverManagerDataSource(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))
                .sql("CREATE DATABASE " + name)
                .update();
        String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + name;
        return new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
    }

    /**
     * What ticket sales left behind, written the way they wrote it: an organizer and a buyer, a deposit into the
     * buyer's wallet, one sale paid from it to the organizer's wallet, and the events of the outbox.
     */
    private record Sales(UUID publishedTicketEvent, UUID pendingTransferEvent) {

        static Sales write(JdbcClient jdbc) {
            UUID organizer = UUID.randomUUID();
            UUID buyer = UUID.randomUUID();
            UUID payoutWallet = UUID.randomUUID();
            UUID buyerWallet = UUID.randomUUID();
            UUID deposit = UUID.randomUUID();
            UUID purchase = UUID.randomUUID();
            UUID event = UUID.randomUUID();
            UUID ticketClass = UUID.randomUUID();
            UUID order = UUID.randomUUID();
            UUID publishedTicketEvent = UUID.randomUUID();
            UUID pendingTicketEvent = UUID.randomUUID();
            UUID pendingTransferEvent = UUID.randomUUID();
            jdbc.sql("""
                    BEGIN;
                    INSERT INTO users (id, email, password_hash, role) VALUES
                        (:organizer, 'organizer@example.com', 'hash', 'ORGANIZER'),
                        (:buyer, 'buyer@example.com', 'hash', 'USER');
                    INSERT INTO accounts (id, type, balance, owner_id) VALUES
                        (:payoutWallet, 'USER_WALLET', 200000, :organizer),
                        (:buyerWallet, 'USER_WALLET', 300000, :buyer);
                    UPDATE accounts SET balance = balance - 500000 WHERE code = 'system:funding';
                    INSERT INTO ledger_transactions (id, type) VALUES (:deposit, 'DEPOSIT'), (:purchase, 'TICKET_PURCHASE');
                    INSERT INTO entries (transaction_id, account_id, amount, balance_after) VALUES
                        (:deposit, (SELECT id FROM accounts WHERE code = 'system:funding'), -500000, -500000),
                        (:deposit, :buyerWallet, 500000, 500000),
                        (:purchase, :buyerWallet, -200000, 300000),
                        (:purchase, :payoutWallet, 200000, 200000);
                    INSERT INTO events (id, organizer_id, payout_wallet_id, name, starts_at)
                        VALUES (:event, :organizer, :payoutWallet, 'Concert', now() + interval '30 days');
                    INSERT INTO ticket_classes (id, event_id, name, price, total_qty, remaining)
                        VALUES (:ticketClass, :event, 'A', 100000, 10, 8);
                    INSERT INTO ticket_orders (id, ticket_class_id, buyer_id, wallet_id, quantity, amount, ledger_transaction_id)
                        VALUES (:order, :ticketClass, :buyer, :buyerWallet, 2, 200000, :purchase);
                    INSERT INTO outbox_events (id, topic, aggregate_type, aggregate_id, event_type, event_version, payload, published_at) VALUES
                        (:publishedTicketEvent, 'ledgerly.tickets.v1', 'TicketOrder', :order, 'TicketPurchased', 1, '{}', now()),
                        (:pendingTicketEvent, 'ledgerly.tickets.v1', 'TicketOrder', gen_random_uuid(), 'TicketPurchased', 1, '{}', NULL),
                        (:pendingTransferEvent, 'ledgerly.transfers.v1', 'LedgerTransaction', gen_random_uuid(), 'TransferCompleted', 1, '{}', NULL);
                    COMMIT;
                    """)
                    .param("organizer", organizer)
                    .param("buyer", buyer)
                    .param("payoutWallet", payoutWallet)
                    .param("buyerWallet", buyerWallet)
                    .param("deposit", deposit)
                    .param("purchase", purchase)
                    .param("event", event)
                    .param("ticketClass", ticketClass)
                    .param("order", order)
                    .param("publishedTicketEvent", publishedTicketEvent)
                    .param("pendingTicketEvent", pendingTicketEvent)
                    .param("pendingTransferEvent", pendingTransferEvent)
                    .update();
            return new Sales(publishedTicketEvent, pendingTransferEvent);
        }
    }
}
