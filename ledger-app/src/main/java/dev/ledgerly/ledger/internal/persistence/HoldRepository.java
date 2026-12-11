package dev.ledgerly.ledger.internal.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class HoldRepository {

    public enum Status {
        ACTIVE,
        CAPTURED,
        RELEASED
    }

    /** A hold as stored. {@code amount} is in the minor unit of the account's currency. */
    public record HoldRow(UUID id, UUID accountId, long amount, Status status) {}

    private final JdbcClient jdbc;

    HoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records an active hold.
     *
     * @throws org.springframework.dao.DuplicateKeyException if a hold for this reference exists
     */
    public UUID insert(UUID accountId, UUID reference, long amount) {
        return jdbc.sql("INSERT INTO holds (account_id, reference, amount) VALUES (:account, :reference, :amount)"
                        + " RETURNING id")
                .param("account", accountId)
                .param("reference", reference)
                .param("amount", amount)
                .query(UUID.class)
                .single();
    }

    public Optional<HoldRow> findByReference(UUID reference) {
        return jdbc.sql("SELECT id, account_id, amount, status FROM holds WHERE reference = :reference")
                .param("reference", reference)
                .query((rs, row) -> new HoldRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("account_id", UUID.class),
                        rs.getLong("amount"),
                        Status.valueOf(rs.getString("status"))))
                .optional();
    }

    /**
     * Closes the hold if it is still active. Only one of two calls racing on the same hold sees {@code true}: the
     * second waits for the first one's row lock, then finds the hold no longer active.
     *
     * @return whether this call closed it
     */
    public boolean close(UUID reference, Status status) {
        if (status == Status.ACTIVE) {
            throw new IllegalArgumentException("a hold is closed as captured or released, not " + status);
        }
        return jdbc.sql("UPDATE holds SET status = :status, closed_at = now()"
                                + " WHERE reference = :reference AND status = 'ACTIVE'")
                        .param("status", status.name())
                        .param("reference", reference)
                        .update()
                == 1;
    }
}
