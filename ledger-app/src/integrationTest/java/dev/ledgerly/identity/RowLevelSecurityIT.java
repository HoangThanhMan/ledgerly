package dev.ledgerly.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.ledgerly.AbstractIntegrationTest;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database itself keeps each merchant's rows from every other merchant, whatever the Java code forgets: the
 * application's connections run as a role that row-level security applies to, and a merchant is chosen per
 * transaction with {@code set_config('app.merchant_id', ..., true)}.
 */
class RowLevelSecurityIT extends AbstractIntegrationTest {

    private final DataSource applicationPool;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    /** A pool of the application's kind with a single connection, so every transaction below runs on the same one. */
    private HikariDataSource oneConnection;

    private JdbcClient onOneConnection;
    private TransactionTemplate transactionOnOneConnection;
    private UUID merchantA;
    private UUID merchantB;

    RowLevelSecurityIT(
            @Autowired DataSource applicationPool,
            @Autowired JdbcClient jdbc,
            @Autowired TransactionTemplate transaction) {
        this.applicationPool = applicationPool;
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    @BeforeEach
    void twoMerchantsWithAKeyEach() throws SQLException {
        HikariConfig config = new HikariConfig();
        // Unwrapped: the pool is behind the proxy that traces every statement.
        applicationPool.unwrap(HikariDataSource.class).copyStateTo(config);
        config.setPoolName("row-level-security-it");
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(1);
        oneConnection = new HikariDataSource(config);
        onOneConnection = JdbcClient.create(oneConnection);
        transactionOnOneConnection = new TransactionTemplate(new DataSourceTransactionManager(oneConnection));

        UUID owner = TestUsers.create(jdbc);
        merchantA = insertMerchant(owner);
        merchantB = insertMerchant(owner);
        insertKey(merchantA, owner);
        insertKey(merchantB, owner);
    }

    @AfterEach
    void closePool() {
        oneConnection.close();
    }

    @Test
    void theApplicationRunsAsARoleThatRowLevelSecurityAppliesTo() {
        assertThat(jdbc.sql("SELECT current_user").query(String.class).single()).isEqualTo("ledgerly_app");
        assertThat(jdbc.sql("SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user")
                        .query(Boolean.class)
                        .single())
                .isFalse();
    }

    /**
     * A superuser or the owner that switched to the role could switch back with {@code RESET ROLE}, so the application
     * logs in as the role itself.
     */
    @Test
    void theApplicationCannotSwitchToARoleThatBypassesRowLevelSecurity() {
        assertThat(jdbc.sql("SELECT session_user").query(String.class).single()).isEqualTo("ledgerly_app");

        jdbc.sql("RESET ROLE").update();

        assertThat(jdbc.sql("SELECT current_user").query(String.class).single()).isEqualTo("ledgerly_app");
        assertThatThrownBy(() -> jdbc.sql("SET ROLE ledgerly").update()).isInstanceOf(DataAccessException.class);
    }

    @Test
    void withoutAMerchantNoKeyIsVisible() {
        List<UUID> inATransaction = transaction.execute(status -> keyMerchants(jdbc));

        assertThat(inATransaction).isEmpty();
        assertThat(keyMerchants(jdbc)).isEmpty();
    }

    @Test
    void aMerchantSeesOnlyItsOwnKeys() {
        List<UUID> visible = transaction.execute(status -> {
            actFor(jdbc, merchantA);
            return keyMerchants(jdbc);
        });

        assertThat(visible).containsExactly(merchantA);
    }

    @Test
    void theMerchantOfOneTransactionDoesNotCarryOverToTheNextOnTheSameConnection() {
        Integer first = transactionOnOneConnection.execute(status -> {
            actFor(onOneConnection, merchantA);
            assertThat(keyMerchants(onOneConnection)).containsExactly(merchantA);
            return backendPid(onOneConnection);
        });

        Integer second = transactionOnOneConnection.execute(status -> {
            assertThat(keyMerchants(onOneConnection)).isEmpty();
            return backendPid(onOneConnection);
        });

        Integer third = transactionOnOneConnection.execute(status -> {
            actFor(onOneConnection, merchantB);
            assertThat(keyMerchants(onOneConnection)).containsExactly(merchantB);
            return backendPid(onOneConnection);
        });

        assertThat(first).isNotNull();
        assertThat(second).isEqualTo(first);
        assertThat(third).isEqualTo(first);
    }

    @Test
    void aKeyCannotBeWrittenForAnotherMerchant() {
        UUID owner = TestUsers.create(jdbc);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                    actFor(jdbc, merchantA);
                    insertKeyRow(jdbc, merchantB, owner);
                }))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("violates row-level security policy");
    }

    private static void actFor(JdbcClient jdbc, UUID merchant) {
        jdbc.sql("SELECT set_config('app.merchant_id', :merchant, true)")
                .param("merchant", merchant.toString())
                .query(String.class)
                .single();
    }

    /** The merchants of the keys this merchant may see, among the two of this test. */
    private List<UUID> keyMerchants(JdbcClient jdbc) {
        return jdbc.sql("SELECT merchant_id FROM api_keys WHERE merchant_id IN (:a, :b) ORDER BY merchant_id")
                .param("a", merchantA)
                .param("b", merchantB)
                .query((rows, row) -> rows.getObject("merchant_id", UUID.class))
                .list();
    }

    private static int backendPid(JdbcClient jdbc) {
        return jdbc.sql("SELECT pg_backend_pid()").query(Integer.class).single();
    }

    private UUID insertMerchant(UUID owner) {
        UUID payout = jdbc.sql("INSERT INTO accounts (type, currency) VALUES ('MERCHANT_PAYOUT', 'VND') RETURNING id")
                .query(UUID.class)
                .single();
        UUID merchant = jdbc.sql(
                        "INSERT INTO merchants (name, payout_account_id) VALUES ('Shop', :payout) RETURNING id")
                .param("payout", payout)
                .query(UUID.class)
                .single();
        jdbc.sql("INSERT INTO memberships (merchant_id, user_id, role) VALUES (:merchant, :owner, 'OWNER')")
                .param("merchant", merchant)
                .param("owner", owner)
                .update();
        return merchant;
    }

    private void insertKey(UUID merchant, UUID owner) {
        transaction.executeWithoutResult(status -> {
            actFor(jdbc, merchant);
            insertKeyRow(jdbc, merchant, owner);
        });
    }

    private static void insertKeyRow(JdbcClient jdbc, UUID merchant, UUID owner) {
        String prefix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        jdbc.sql("""
                        INSERT INTO api_keys (merchant_id, name, prefix, secret_hash, scopes, created_by)
                        VALUES (:merchant, 'test', :prefix, sha256('secret'::bytea), ARRAY['payments:read'], :owner)
                        """)
                .param("merchant", merchant)
                .param("prefix", prefix)
                .param("owner", owner)
                .update();
    }
}
