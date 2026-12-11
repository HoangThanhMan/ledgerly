package dev.ledgerly.payments.internal.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RefundRepository {

    private final JdbcClient jdbc;

    RefundRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records a refund that was posted. Exactly one of {@code userId} and {@code keyId} says who asked for it.
     *
     * @return when it was recorded
     */
    public Instant insert(
            UUID id, UUID paymentId, long amount, UUID transactionId, @Nullable UUID userId, @Nullable UUID keyId) {
        return jdbc.sql("INSERT INTO refunds (id, payment_id, amount, transaction_id, requested_by_user,"
                        + " requested_by_key) VALUES (:id, :payment, :amount, :transaction, :user, :key)"
                        + " RETURNING created_at")
                .param("id", id)
                .param("payment", paymentId)
                .param("amount", amount)
                .param("transaction", transactionId)
                .param("user", userId)
                .param("key", keyId)
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
    }
}
