package dev.ledgerly.payments.internal.persistence;

import dev.ledgerly.payments.internal.domain.DeclineReason;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.shared.Money;
import dev.ledgerly.shared.database.RowLocks;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {

    private static final String COLUMNS = "id, merchant_id, customer_id, wallet_id, amount, currency, refunded_amount,"
            + " merchant_reference, status, decline_reason, created_at, decided_at";

    /** A payment as stored. */
    public record PaymentRow(
            UUID id,
            UUID merchantId,
            UUID customerId,
            UUID walletId,
            Money amount,
            Money refunded,
            @Nullable String merchantReference,
            PaymentStatus status,
            @Nullable DeclineReason declineReason,
            Instant createdAt,
            @Nullable Instant decidedAt) {}

    /** A payment locked in a waiting status, and whether the deadline of that status has passed. */
    public record Locked(PaymentRow payment, boolean overdue) {}

    /** A payment past its deadline, and the status it is stuck in. */
    public record Overdue(UUID id, PaymentStatus status) {}

    private final JdbcClient jdbc;
    private final Duration lockTimeout;

    PaymentRepository(JdbcClient jdbc, @Value("${ledgerly.payments.lock-timeout:2s}") Duration lockTimeout) {
        this.jdbc = jdbc;
        this.lockTimeout = lockTimeout;
    }

    /**
     * A new payment id, before anything is written. The hold is placed under it first: a payment whose money cannot
     * be held is never written at all.
     */
    public UUID newId() {
        return jdbc.sql("SELECT uuidv7()").query(UUID.class).single();
    }

    public void insert(
            UUID id,
            UUID merchantId,
            UUID customerId,
            UUID walletId,
            Money amount,
            @Nullable String merchantReference,
            Instant riskDeadline) {
        jdbc.sql("INSERT INTO payments (id, merchant_id, customer_id, wallet_id, amount, currency, merchant_reference,"
                        + " risk_deadline) VALUES (:id, :merchant, :customer, :wallet, :amount, :currency, :reference,"
                        + " :deadline)")
                .param("id", id)
                .param("merchant", merchantId)
                .param("customer", customerId)
                .param("wallet", walletId)
                .param("amount", amount.amount())
                .param("currency", amount.currency().getCurrencyCode())
                .param("reference", merchantReference)
                .param("deadline", OffsetDateTime.ofInstant(riskDeadline, ZoneOffset.UTC))
                .update();
    }

    public Optional<PaymentRow> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE id = :id")
                .param("id", id)
                .query(PaymentRepository::toRow)
                .optional();
    }

    /**
     * Payments of a merchant, newest first: those older than {@code after} if it is given, in {@code status} if it is
     * given. Ids are UUIDv7, so their order is the order the payments were made in.
     */
    public List<PaymentRow> byMerchant(
            UUID merchantId, @Nullable PaymentStatus status, @Nullable UUID after, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE merchant_id = :merchant"
                        + " AND (CAST(:status AS text) IS NULL OR status = :status)"
                        + " AND (CAST(:after AS uuid) IS NULL OR id < :after)"
                        + " ORDER BY id DESC LIMIT :limit")
                .param("merchant", merchantId)
                .param("status", status == null ? null : status.name())
                .param("after", after)
                .param("limit", limit)
                .query(PaymentRepository::toRow)
                .list();
    }

    /**
     * Locks the payment until the transaction ends, if it is in the expected status. Of two transactions that decide
     * the same payment, the second waits here and then finds the status changed. The payment row is always locked
     * before any account, so deciding a payment cannot deadlock with a posting.
     *
     * <p>The wait for the lock is bounded by {@code ledgerly.payments.lock-timeout}.
     *
     * @return the payment, or empty if it does not exist or is in another status
     * @throws org.springframework.dao.CannotAcquireLockException if another transaction holds the payment for longer
     */
    public Optional<Locked> lockIn(UUID id, PaymentStatus expected) {
        return RowLocks.lockWithin(jdbc, lockTimeout, "payment " + id, () -> lock(id, expected, ""));
    }

    /**
     * Like {@link #lockIn}, but does not wait: a payment another transaction holds is passed over, as if it were in
     * another status. For background jobs, which come back to it in their next round, while whoever holds it is
     * likely deciding it already.
     */
    public Optional<Locked> lockInUnlessBusy(UUID id, PaymentStatus expected) {
        return lock(id, expected, " SKIP LOCKED");
    }

    private Optional<Locked> lock(UUID id, PaymentStatus expected, String waitPolicy) {
        return jdbc.sql("SELECT " + COLUMNS
                        + ", coalesce(CASE status WHEN 'PENDING_RISK' THEN risk_deadline"
                        + " WHEN 'IN_REVIEW' THEN review_deadline END < now(), false) AS overdue"
                        + " FROM payments WHERE id = :id AND status = :status FOR NO KEY UPDATE" + waitPolicy)
                .param("id", id)
                .param("status", expected.name())
                .query((rs, row) -> new Locked(toRow(rs, row), rs.getBoolean("overdue")))
                .optional();
    }

    /** Marks a payment that {@link #lockIn} locked as captured. */
    public void markCaptured(UUID id, UUID captureTransactionId) {
        requireOne(
                jdbc.sql("UPDATE payments SET status = 'CAPTURED', capture_transaction_id = :transaction,"
                                + " decided_at = now() WHERE id = :id")
                        .param("transaction", captureTransactionId)
                        .param("id", id)
                        .update(),
                id);
    }

    /** Marks a payment that {@link #lockIn} locked as declined. */
    public void markDeclined(UUID id, DeclineReason reason) {
        requireOne(
                jdbc.sql("UPDATE payments SET status = 'DECLINED', decline_reason = :reason, decided_at = now()"
                                + " WHERE id = :id")
                        .param("reason", reason.code())
                        .param("id", id)
                        .update(),
                id);
    }

    /** Marks a payment that {@link #lockIn} locked as waiting for an operator until {@code deadline}. */
    public void markInReview(UUID id, Instant deadline) {
        requireOne(
                jdbc.sql("UPDATE payments SET status = 'IN_REVIEW', review_deadline = :deadline WHERE id = :id")
                        .param("deadline", OffsetDateTime.ofInstant(deadline, ZoneOffset.UTC))
                        .param("id", id)
                        .update(),
                id);
    }

    /**
     * Adds a refund to the payment, if it is captured and the refunds stay within its amount. The update locks the
     * payment row, so of two refunds racing on one payment the second waits, then sees the first one's total. The
     * wait is bounded as for {@link #lockIn}.
     *
     * @return whether the refund fits
     * @throws org.springframework.dao.CannotAcquireLockException if another transaction holds the payment for longer
     */
    public boolean addRefunded(UUID id, long amount) {
        int updated = RowLocks.lockWithin(
                jdbc,
                lockTimeout,
                "payment " + id,
                () -> jdbc.sql("UPDATE payments SET refunded_amount = refunded_amount + :amount"
                                + " WHERE id = :id AND status = 'CAPTURED' AND refunded_amount + :amount <= amount")
                        .param("amount", amount)
                        .param("id", id)
                        .update());
        return updated == 1;
    }

    /** Payments waiting for screening, the ones closest to their deadline first. */
    public List<PaymentRow> pending(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE status = 'PENDING_RISK'"
                        + " ORDER BY risk_deadline LIMIT :limit")
                .param("limit", limit)
                .query(PaymentRepository::toRow)
                .list();
    }

    /** Payments still pending or in review after their deadline. */
    public List<Overdue> overdue(int limit) {
        return jdbc.sql("(SELECT id, status FROM payments WHERE status = 'PENDING_RISK' AND risk_deadline < now()"
                        + " ORDER BY risk_deadline LIMIT :limit)"
                        + " UNION ALL (SELECT id, status FROM payments WHERE status = 'IN_REVIEW'"
                        + " AND review_deadline < now() ORDER BY review_deadline LIMIT :limit)")
                .param("limit", limit)
                .query((rs, row) ->
                        new Overdue(rs.getObject("id", UUID.class), PaymentStatus.valueOf(rs.getString("status"))))
                .list();
    }

    private static void requireOne(int updated, UUID id) {
        if (updated != 1) {
            throw new IllegalStateException("payment " + id + " vanished while it was locked");
        }
    }

    private static PaymentRow toRow(ResultSet rs, int row) throws SQLException {
        Currency currency = Currency.getInstance(rs.getString("currency"));
        String reason = rs.getString("decline_reason");
        OffsetDateTime decidedAt = rs.getObject("decided_at", OffsetDateTime.class);
        return new PaymentRow(
                rs.getObject("id", UUID.class),
                rs.getObject("merchant_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("wallet_id", UUID.class),
                Money.of(rs.getLong("amount"), currency),
                Money.of(rs.getLong("refunded_amount"), currency),
                rs.getString("merchant_reference"),
                PaymentStatus.valueOf(rs.getString("status")),
                reason == null ? null : DeclineReason.ofCode(reason),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                decidedAt == null ? null : decidedAt.toInstant());
    }
}
