package dev.ledgerly.shared.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.postgresql.PGConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Lets the application's connections log in as {@value #ROLE}, the role that row-level security applies to.
 *
 * <p>The application must not log in as the owner of the tables or as a superuser, not even to switch to
 * {@value #ROLE} afterwards: {@code RESET ROLE} would switch back, and the owner and superusers bypass row-level
 * security. Only Flyway logs in as the owner. After every migration run, on the owner's connection, this gives
 * {@value #ROLE} the right to log in and the password of {@code spring.datasource.password}. So the password in the
 * application's settings is the one in the database, and changing it needs nothing but a restart.
 *
 * <p>The password is hashed here, so it travels and is logged by the server only as a hash. Instances that start
 * together take turns: PostgreSQL refuses two concurrent changes of one role.
 */
@Component
class ApplicationLogin implements Callback {

    static final String ROLE = "ledgerly_app";

    private final String username;
    private final String password;

    ApplicationLogin(
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password) {
        this.username = username;
        this.password = password;
    }

    @Override
    public boolean supports(Event event, Context context) {
        return event == Event.AFTER_MIGRATE;
    }

    /** It commits a transaction of its own, so Flyway must not have one open. */
    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
        return false;
    }

    @Override
    public void handle(Event event, Context context) {
        if (!ROLE.equals(username)) {
            throw new IllegalStateException("spring.datasource.username must be " + ROLE + ", the role row-level"
                    + " security applies to, not " + username);
        }
        if (password.isBlank()) {
            throw new IllegalStateException("spring.datasource.password is empty");
        }
        try {
            allowLogin(context.getConnection());
        } catch (SQLException e) {
            throw new IllegalStateException("could not let " + ROLE + " log in", e);
        }
    }

    private void allowLogin(Connection connection) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT pg_advisory_xact_lock(hashtext('ledgerly: " + ROLE + " login'))");
            statement.execute("ALTER ROLE " + ROLE + " WITH LOGIN");
            // null: hash the way the server's password_encryption says, SCRAM-SHA-256 by default.
            connection.unwrap(PGConnection.class).alterUserPassword(ROLE, password.toCharArray(), null);
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    @Override
    public String getCallbackName() {
        return "application login";
    }
}
