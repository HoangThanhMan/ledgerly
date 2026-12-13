package dev.ledgerly.payments.internal.application;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One page of a merchant's payments, newest first.
 *
 * @param nextCursor the id to pass as {@code after} for the next, older page, or {@code null} on the last page
 */
public record PaymentPage(List<PaymentView> items, @Nullable UUID nextCursor) {}
