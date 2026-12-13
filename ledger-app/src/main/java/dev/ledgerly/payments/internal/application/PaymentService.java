package dev.ledgerly.payments.internal.application;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.Merchants;
import dev.ledgerly.identity.Requester;
import dev.ledgerly.identity.Role;
import dev.ledgerly.ledger.AccountType;
import dev.ledgerly.ledger.AccountView;
import dev.ledgerly.ledger.HoldResult;
import dev.ledgerly.ledger.LedgerApi;
import dev.ledgerly.ledger.PostingResult;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.payments.internal.persistence.PaymentRepository;
import dev.ledgerly.payments.internal.persistence.PaymentRepository.PaymentRow;
import dev.ledgerly.shared.Money;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates payments and shows them to whoever may see them: the customer who paid, the merchant paid (its members,
 * or its API keys with {@value #READ_SCOPE}) and platform operators. To anyone else a payment is absent, like one
 * that does not exist.
 */
@Service
public class PaymentService {

    public static final String READ_SCOPE = "payments:read";

    private final PaymentRepository payments;
    private final LedgerApi ledger;
    private final Merchants merchants;
    private final Duration riskTimeout;

    PaymentService(
            PaymentRepository payments,
            LedgerApi ledger,
            Merchants merchants,
            @Value("${ledgerly.payments.risk-timeout:30s}") Duration riskTimeout) {
        this.payments = payments;
        this.ledger = ledger;
        this.merchants = merchants;
        this.riskTimeout = riskTimeout;
    }

    /**
     * Holds the amount in the caller's wallet and records the payment as waiting for screening, in one database
     * transaction. A payment whose money cannot be held is not recorded.
     */
    @Transactional
    public CreatePaymentResult create(
            Caller caller, UUID merchantId, UUID walletId, Money amount, @Nullable String merchantReference) {
        if (merchants.find(merchantId).isEmpty()) {
            return new CreatePaymentResult.MerchantNotFound(merchantId);
        }
        Optional<AccountView> wallet = ledger.findAccount(walletId)
                .filter(account -> account.type() == AccountType.USER_WALLET)
                .filter(account -> caller.userId().equals(account.ownerId()));
        if (wallet.isEmpty()) {
            return new CreatePaymentResult.WalletNotFound(walletId);
        }
        if (!wallet.get().balance().currency().equals(amount.currency())) {
            return new CreatePaymentResult.CurrencyMismatch(
                    walletId, wallet.get().balance().currency(), amount.currency());
        }

        UUID paymentId = payments.newId();
        return switch (ledger.placeHold(walletId, amount, paymentId)) {
            case HoldResult.Placed placed -> {
                payments.insert(
                        paymentId,
                        merchantId,
                        caller.userId(),
                        walletId,
                        amount,
                        merchantReference,
                        Instant.now().plus(riskTimeout));
                yield new CreatePaymentResult.Accepted(
                        PaymentView.of(payments.find(paymentId).orElseThrow()));
            }
            case HoldResult.Rejected rejected ->
                switch (rejected.reason()) {
                    case PostingResult.InsufficientFunds funds ->
                        new CreatePaymentResult.InsufficientFunds(walletId, funds.available(), funds.requested());
                    case PostingResult.CurrencyMismatch mismatch ->
                        new CreatePaymentResult.CurrencyMismatch(
                                walletId, mismatch.accountCurrency(), mismatch.postingCurrency());
                    case PostingResult.AccountNotFound notFound -> new CreatePaymentResult.WalletNotFound(walletId);
                    case PostingResult.BalanceLimitExceeded exceeded ->
                        throw new IllegalStateException("holding money cannot exceed a balance limit: " + exceeded);
                };
        };
    }

    @Transactional(readOnly = true)
    public PaymentLookup find(Requester requester, UUID paymentId) {
        Optional<PaymentRow> payment = payments.find(paymentId);
        if (payment.isEmpty()) {
            return new PaymentLookup.NotFound();
        }
        UUID merchantId = payment.get().merchantId();
        if (requester instanceof Requester.MerchantKey key
                && key.merchantId().equals(merchantId)
                && !key.allows(READ_SCOPE)) {
            return new PaymentLookup.MissingScope(READ_SCOPE);
        }
        boolean visible = switch (requester) {
            case Requester.User user -> {
                Caller caller = user.caller();
                Caller.Acting acting = caller.acting();
                yield caller.role() == Role.OPS
                        || caller.userId().equals(payment.get().customerId())
                        || (acting != null && acting.merchantId().equals(merchantId));
            }
            case Requester.MerchantKey key -> key.merchantId().equals(merchantId);
        };
        return visible ? new PaymentLookup.Found(PaymentView.of(payment.get())) : new PaymentLookup.NotFound();
    }

    /**
     * Like {@link #find}, but while the payment is still being screened, waits up to {@code wait} for its decision.
     * Polls without holding a transaction or connection between looks.
     */
    public PaymentLookup awaitDecision(Requester requester, UUID paymentId, Duration wait) throws InterruptedException {
        long deadline = System.nanoTime() + wait.toNanos();
        PaymentLookup lookup = find(requester, paymentId);
        while (lookup instanceof PaymentLookup.Found found
                && found.payment().status() == PaymentStatus.PENDING_RISK
                && System.nanoTime() < deadline) {
            Thread.sleep(Math.min(100, Math.max(1, (deadline - System.nanoTime()) / 1_000_000)));
            lookup = find(requester, paymentId);
        }
        return lookup;
    }
}
