package dev.ledgerly.payments.internal.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RefundRepository {

    /** A refund as stored, its amount in the payment's minor units. */
    public record RefundRow(UUID id, UUID paymentId, long amount, Instant createdAt) {}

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

    /** The refunds of a payment, oldest first. */
    public List<RefundRow> byPayment(UUID paymentId) {
        return jdbc.sql("SELECT id, payment_id, amount, created_at FROM refunds WHERE payment_id = :payment"
                        + " ORDER BY id")
                .param("payment", paymentId)
                .query((rs, row) -> new RefundRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("payment_id", UUID.class),
                        rs.getLong("amount"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
