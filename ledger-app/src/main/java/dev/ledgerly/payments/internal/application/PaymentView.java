package dev.ledgerly.payments.internal.application;

import dev.ledgerly.payments.internal.domain.DeclineReason;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.payments.internal.persistence.PaymentRepository.PaymentRow;
import dev.ledgerly.shared.Money;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** A payment as the API shows it. */
public record PaymentView(
        UUID id,
        UUID merchantId,
        UUID walletId,
        Money amount,
        Money refunded,
        @Nullable String merchantReference,
        PaymentStatus status,
        @Nullable DeclineReason declineReason,
        Instant createdAt,
        @Nullable Instant decidedAt) {

    static PaymentView of(PaymentRow row) {
        return new PaymentView(
                row.id(),
                row.merchantId(),
                row.walletId(),
                row.amount(),
                row.refunded(),
                row.merchantReference(),
                row.status(),
                row.declineReason(),
                row.createdAt(),
                row.decidedAt());
    }
}
