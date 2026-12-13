package dev.ledgerly.payments.internal.application;

import dev.ledgerly.shared.Money;
import java.time.Instant;
import java.util.UUID;

/** A refund as the API shows it. */
public record RefundView(UUID id, UUID paymentId, Money amount, Instant createdAt) {}
