package dev.ledgerly.payments.internal.application;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.Requester;
import dev.ledgerly.identity.Role;
import dev.ledgerly.ledger.LedgerApi;
import dev.ledgerly.ledger.Posting;
import dev.ledgerly.ledger.PostingRequest;
import dev.ledgerly.ledger.PostingResult;
import dev.ledgerly.ledger.TransactionType;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.payments.internal.persistence.PaymentRepository;
import dev.ledgerly.payments.internal.persistence.PaymentRepository.PaymentRow;
import dev.ledgerly.payments.internal.persistence.RefundRepository;
import dev.ledgerly.shared.Money;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gives money back on captured payments, in part or in full, any number of times up to the amount paid. Only the
 * merchant paid may: a token that acts for it, one of its API keys with {@value #WRITE_SCOPE}, or a platform
 * operator.
 */
@Service
public class RefundService {

    public static final String WRITE_SCOPE = "payments:write";

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final LedgerApi ledger;

    RefundService(PaymentRepository payments, RefundRepository refunds, LedgerApi ledger) {
        this.payments = payments;
        this.refunds = refunds;
        this.ledger = ledger;
    }

    /**
     * Raises the payment's refunded amount, moves the money from the merchant's clearing account to the customer's
     * wallet and records the refund, in one database transaction. The payment row is locked first and the accounts
     * after it, in the same order as a capture, so refunds and captures cannot deadlock.
     */
    @Transactional
    public RefundResult refund(Requester requester, UUID paymentId, Money amount) {
        Optional<PaymentRow> found = payments.find(paymentId);
        if (found.isEmpty()) {
            return new RefundResult.PaymentNotFound();
        }
        PaymentRow payment = found.get();
        Optional<RefundResult> refused = refusal(requester, payment);
        if (refused.isPresent()) {
            return refused.get();
        }
        if (!payment.amount().currency().equals(amount.currency())) {
            return new RefundResult.CurrencyMismatch(payment.amount().currency(), amount.currency());
        }

        if (!payments.addRefunded(paymentId, amount.amount())) {
            // The update found the payment in another status, or with too little left. Read again to tell which.
            PaymentRow now = payments.find(paymentId).orElseThrow();
            return now.status() != PaymentStatus.CAPTURED
                    ? new RefundResult.NotCaptured(now.status())
                    : new RefundResult.ExceedsPayment(now.amount().minus(now.refunded()));
        }

        UUID refundId = payments.newId();
        UUID clearing = ledger.clearingAccount(payment.merchantId(), amount.currency());
        PostingResult posted = ledger.post(new PostingRequest(
                TransactionType.REFUND,
                refundId.toString(),
                List.of(new Posting(clearing, amount.negate()), new Posting(payment.walletId(), amount))));
        if (!(posted instanceof PostingResult.Posted transaction)) {
            // Until settlement exists, the clearing account holds every capture not yet refunded.
            throw new IllegalStateException("refund of payment " + paymentId + " was rejected: " + posted);
        }
        Instant createdAt = refunds.insert(
                refundId, paymentId, amount.amount(), transaction.transactionId(), userOf(requester), keyOf(requester));
        return new RefundResult.Refunded(refundId, paymentId, amount, createdAt);
    }

    /** Why the requester may not refund this payment, if it may not. */
    private static Optional<RefundResult> refusal(Requester requester, PaymentRow payment) {
        return switch (requester) {
            case Requester.User user -> {
                Caller caller = user.caller();
                Caller.Acting acting = caller.acting();
                if (caller.role() == Role.OPS
                        || (acting != null && acting.merchantId().equals(payment.merchantId()))) {
                    yield Optional.empty();
                }
                yield Optional.of(
                        caller.userId().equals(payment.customerId())
                                ? new RefundResult.NotTheMerchant()
                                : new RefundResult.PaymentNotFound());
            }
            case Requester.MerchantKey key -> {
                if (!key.merchantId().equals(payment.merchantId())) {
                    yield Optional.of(new RefundResult.PaymentNotFound());
                }
                yield key.allows(WRITE_SCOPE)
                        ? Optional.empty()
                        : Optional.of(new RefundResult.MissingScope(WRITE_SCOPE));
            }
        };
    }

    private static @Nullable UUID userOf(Requester requester) {
        return requester instanceof Requester.User user ? user.caller().userId() : null;
    }

    private static @Nullable UUID keyOf(Requester requester) {
        return requester instanceof Requester.MerchantKey key ? key.keyId() : null;
    }
}
