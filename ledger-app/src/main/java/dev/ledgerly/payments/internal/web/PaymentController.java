package dev.ledgerly.payments.internal.web;

import dev.ledgerly.idempotency.IdempotentRequests;
import dev.ledgerly.idempotency.IdempotentRequests.Reply;
import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.Requester;
import dev.ledgerly.identity.Role;
import dev.ledgerly.payments.internal.application.CreatePaymentResult;
import dev.ledgerly.payments.internal.application.PaymentDecisions;
import dev.ledgerly.payments.internal.application.PaymentListing;
import dev.ledgerly.payments.internal.application.PaymentLookup;
import dev.ledgerly.payments.internal.application.PaymentService;
import dev.ledgerly.payments.internal.application.PaymentView;
import dev.ledgerly.payments.internal.application.RefundListing;
import dev.ledgerly.payments.internal.application.RefundResult;
import dev.ledgerly.payments.internal.application.RefundService;
import dev.ledgerly.payments.internal.domain.Decision;
import dev.ledgerly.payments.internal.domain.DeclineReason;
import dev.ledgerly.payments.internal.domain.PaymentStatus;
import dev.ledgerly.shared.problem.ProblemException;
import dev.ledgerly.shared.problem.ProblemResponses;
import dev.ledgerly.shared.problem.ProblemType;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Payments", description = "Pay a merchant from a wallet.")
@RunsIn(AppRole.API)
@RestController
@RequestMapping("/v1/payments")
class PaymentController {

    /** At most five seconds, in seconds or milliseconds: {@code 2s}, {@code 500ms}. */
    private static final String WAIT_PATTERN = "([0-9]{1,4})(ms|s)";

    private static final java.util.regex.Pattern WAIT = java.util.regex.Pattern.compile(WAIT_PATTERN);

    private static final Duration MAX_WAIT = Duration.ofSeconds(5);

    private final PaymentService payments;
    private final PaymentDecisions decisions;
    private final RefundService refunds;
    private final IdempotentRequests idempotent;

    PaymentController(
            PaymentService payments, PaymentDecisions decisions, RefundService refunds, IdempotentRequests idempotent) {
        this.payments = payments;
        this.decisions = decisions;
        this.refunds = refunds;
        this.idempotent = idempotent;
    }

    @Operation(operationId = "createPayment", summary = "Pay a merchant", description = """
            Holds `amount` in the caller's wallet and answers 202 with the payment in `PENDING_RISK`. The money \
            stays in the wallet's balance but is no longer available to spend. The payment is then screened: it is \
            `CAPTURED` (the merchant gets the money), `DECLINED` (the money is available again) or `IN_REVIEW` (an \
            operator decides). Read the outcome with `GET /v1/payments/{id}?wait=2s`.

            A payment not screened within 30 seconds is declined with `risk-timeout`, and one left in review for \
            24 hours with `review-expired`: an undecided payment never goes through.

            The call needs an `Idempotency-Key`: sending it again with the same key never holds the money twice. \
            A payment refused with `insufficient-funds` writes nothing and stays refused under its key.""")
    @ApiResponse(
            responseCode = "202",
            description = "The money is held and the payment waits for its decision. Also the answer when the"
                    + " request is retried with the same Idempotency-Key.",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = PaymentResponse.class)),
            headers = {
                @Header(
                        name = "Location",
                        description = "Path of the payment.",
                        schema =
                                @Schema(
                                        type = "string",
                                        example = "/v1/payments/01a11ad9-80a1-7c3d-9e8f-1a2b3c4d5e6f")),
                @Header(
                        name = IdempotentRequests.REPLAYED_HEADER,
                        description = IdempotentRequests.REPLAYED_DOC,
                        schema = @Schema(type = "string", allowableValues = "true"))
            })
    @ProblemResponses({
        ProblemType.UNAUTHENTICATED,
        ProblemType.MERCHANT_NOT_FOUND,
        ProblemType.WALLET_NOT_FOUND,
        ProblemType.IDEMPOTENCY_IN_PROGRESS,
        ProblemType.IDEMPOTENCY_KEY_REUSED,
        ProblemType.INSUFFICIENT_FUNDS,
        ProblemType.CURRENCY_MISMATCH,
        ProblemType.OVERLOADED
    })
    @PostMapping
    ResponseEntity<String> create(
            Caller caller,
            @Parameter(description = IdempotentRequests.KEY_DOC, example = "6f1c2d3e-4a5b-4c6d-8e7f-9a0b1c2d3e4f")
                    @RequestHeader(IdempotentRequests.KEY_HEADER)
                    @Pattern(regexp = IdempotentRequests.KEY_PATTERN, message = IdempotentRequests.KEY_MESSAGE) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request,
            HttpServletRequest http) {
        return idempotent.execute(
                caller.userId(),
                idempotencyKey,
                http,
                request,
                id -> URI.create("/v1/payments/" + id),
                () -> create(caller, request));
    }

    private Reply create(Caller caller, CreatePaymentRequest request) {
        return switch (payments.create(
                caller, request.merchantId(), request.walletId(), request.money(), request.merchantReference())) {
            case CreatePaymentResult.Accepted accepted ->
                new Reply.Accepted(accepted.payment().id(), PaymentResponse.from(accepted.payment()));
            case CreatePaymentResult.MerchantNotFound notFound ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.MERCHANT_NOT_FOUND, "No merchant has id " + notFound.merchantId()));
            case CreatePaymentResult.WalletNotFound notFound ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.WALLET_NOT_FOUND, "Wallet " + notFound.walletId() + " does not exist"));
            case CreatePaymentResult.InsufficientFunds funds ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.INSUFFICIENT_FUNDS,
                        "Wallet " + funds.walletId() + " has " + funds.available() + " available, the payment needs "
                                + funds.requested()));
            case CreatePaymentResult.CurrencyMismatch mismatch ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.CURRENCY_MISMATCH,
                        "Wallet " + mismatch.walletId() + " holds "
                                + mismatch.walletCurrency().getCurrencyCode() + ", the payment is in "
                                + mismatch.requestedCurrency().getCurrencyCode()));
        };
    }

    @Operation(operationId = "listPayments", summary = "List a merchant's payments", description = """
            Returns the payments made to the merchant the caller acts for, newest first: one of its API keys with \
            the scope `payments:read`, or a token that acts for it. A token that acts for no merchant gets \
            `forbidden`. With `status`, only the payments in that status.

            Pages are read by keyset, not by offset: take `nextCursor` from a page and pass it as `after` to get \
            the next, older page. `nextCursor` is null on the last page. Payments made while you page only appear \
            in front of the first page, so no page repeats or skips a payment. A payment may change status while \
            you page: with `status`, it is listed as it was when its page was read.""")
    @ApiResponse(responseCode = "200", description = "One page of payments, newest first.")
    @ProblemResponses({ProblemType.VALIDATION_ERROR, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN})
    @GetMapping
    PaymentPageResponse list(
            Requester requester,
            @Parameter(description = "Return only payments in this status.") @RequestParam(required = false) @Nullable PaymentStatus status,
            @Parameter(
                            description = "Return only payments older than the payment with this id. Pass the"
                                    + " `nextCursor` of the previous page. Leave it out for the first page.",
                            example = "01a11ad9-80a1-7c3d-9e8f-1a2b3c4d5e6f")
                    @RequestParam(required = false)
                    @Nullable UUID after,
            @Parameter(description = "Largest number of payments in the page, from 1 to 100.")
                    @RequestParam(defaultValue = "50")
                    @Min(1) @Max(100) int limit) {
        return switch (payments.list(requester, status, after, limit)) {
            case PaymentListing.Listed listed -> PaymentPageResponse.from(listed.page());
            case PaymentListing.NotActingForAMerchant notActing ->
                throw new ProblemException(
                        ProblemType.FORBIDDEN,
                        "Listing payments needs an API key, or a token that acts for a merchant");
            case PaymentListing.MissingScope missing ->
                throw new ProblemException(ProblemType.FORBIDDEN, "This API key lacks the scope " + missing.scope());
        };
    }

    @Operation(operationId = "getPayment", summary = "Read a payment", description = """
            Returns the payment to the customer who made it, to the merchant paid (a token that acts for it, or \
            one of its API keys with the scope `payments:read`) and to platform operators. Anyone else gets \
            `payment-not-found`, as for a payment that does not exist.

            With `wait`, a payment still in `PENDING_RISK` is held back until it is decided or the wait is over, \
            whichever comes first: `2s`, `500ms`, at most `5s`. Without it, the answer is immediate.""")
    @ApiResponse(responseCode = "200", description = "The payment.")
    @ProblemResponses({
        ProblemType.VALIDATION_ERROR,
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.PAYMENT_NOT_FOUND
    })
    @GetMapping("/{id}")
    PaymentResponse get(
            Requester requester,
            @Parameter(description = "Id of the payment, as returned when it was made.") @PathVariable UUID id,
            @Parameter(description = "How long to wait for the decision of a pending payment.", example = "2s")
                    @RequestParam(required = false)
                    @Pattern(regexp = WAIT_PATTERN, message = "must be a duration such as 2s or 500ms") String wait)
            throws InterruptedException {
        Duration duration = wait == null ? Duration.ZERO : parseWait(wait);
        PaymentLookup lookup =
                duration.isZero() ? payments.find(requester, id) : payments.awaitDecision(requester, id, duration);
        return PaymentResponse.from(found(lookup, id));
    }

    @Operation(operationId = "reviewPayment", summary = "Decide a payment in review", description = """
            Approves or declines a payment that screening sent to review. Only platform operators may. Approving \
            captures the held money for the merchant; declining gives it back (`review-declined`).""")
    @ApiResponse(responseCode = "200", description = "The payment, now CAPTURED or DECLINED.")
    @ProblemResponses({
        ProblemType.VALIDATION_ERROR,
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.PAYMENT_NOT_FOUND,
        ProblemType.PAYMENT_NOT_IN_REVIEW
    })
    @PostMapping("/{id}/review")
    PaymentResponse review(
            Caller caller,
            @Parameter(description = "Id of the payment.") @PathVariable UUID id,
            @Valid @RequestBody ReviewRequest request) {
        if (caller.role() != Role.OPS) {
            throw new ProblemException(ProblemType.FORBIDDEN, "Only a platform operator may review payments");
        }
        Decision decision = switch (request.decision()) {
            case APPROVE -> new Decision.Approve();
            case DECLINE -> new Decision.Decline(DeclineReason.REVIEW_DECLINED);
        };
        boolean applied = decisions.apply(id, PaymentStatus.IN_REVIEW, decision);
        PaymentView payment = found(payments.find(new Requester.User(caller), id), id);
        if (!applied) {
            throw new ProblemException(
                    ProblemType.PAYMENT_NOT_IN_REVIEW, "Payment " + id + " is " + payment.status() + ", not IN_REVIEW");
        }
        return PaymentResponse.from(payment);
    }

    @Operation(operationId = "refundPayment", summary = "Refund a payment", description = """
            Gives `amount` back to the customer's wallet, from the merchant's clearing account. Only a `CAPTURED` \
            payment can be refunded, in part or in full, as many times as needed while the refunds add up to the \
            amount paid at most. Each refund is one database transaction: the payment's `refundedAmount` and the \
            money move together.

            The merchant paid may refund: a token that acts for it, or one of its API keys with the scope \
            `payments:write`. So may platform operators. The customer who paid gets `forbidden`.

            The call needs an `Idempotency-Key`: sending it again with the same key never refunds twice.""")
    @ApiResponse(
            responseCode = "201",
            description = "The money is back in the wallet. Also the answer when the request is retried with the same"
                    + " Idempotency-Key.",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = RefundResponse.class)),
            headers =
                    @Header(
                            name = IdempotentRequests.REPLAYED_HEADER,
                            description = IdempotentRequests.REPLAYED_DOC,
                            schema = @Schema(type = "string", allowableValues = "true")))
    @ProblemResponses({
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.PAYMENT_NOT_FOUND,
        ProblemType.PAYMENT_NOT_CAPTURED,
        ProblemType.REFUND_EXCEEDS_PAYMENT,
        ProblemType.CURRENCY_MISMATCH,
        ProblemType.IDEMPOTENCY_IN_PROGRESS,
        ProblemType.IDEMPOTENCY_KEY_REUSED,
        ProblemType.OVERLOADED
    })
    @PostMapping("/{id}/refunds")
    ResponseEntity<String> refund(
            Requester requester,
            @Parameter(description = "Id of the payment to refund.") @PathVariable UUID id,
            @Parameter(description = IdempotentRequests.KEY_DOC, example = "6f1c2d3e-4a5b-4c6d-8e7f-9a0b1c2d3e4f")
                    @RequestHeader(IdempotentRequests.KEY_HEADER)
                    @Pattern(regexp = IdempotentRequests.KEY_PATTERN, message = IdempotentRequests.KEY_MESSAGE) String idempotencyKey,
            @Valid @RequestBody RefundRequest request,
            HttpServletRequest http) {
        // A user's keys are theirs, an API key's are its own: two keys of one merchant are two clients.
        UUID scope = switch (requester) {
            case Requester.User user -> user.caller().userId();
            case Requester.MerchantKey key -> key.keyId();
        };
        return idempotent.execute(scope, idempotencyKey, http, request, null, () -> refund(requester, id, request));
    }

    @Operation(operationId = "listRefunds", summary = "List the refunds of a payment", description = """
            Returns the refunds of the payment, oldest first: empty for a payment never refunded. Whoever may read \
            the payment may read its refunds: the customer who paid, the merchant paid (a token that acts for it, \
            or one of its API keys with the scope `payments:read`) and platform operators.""")
    @ApiResponse(responseCode = "200", description = "The refunds, oldest first.")
    @ProblemResponses({
        ProblemType.VALIDATION_ERROR,
        ProblemType.UNAUTHENTICATED,
        ProblemType.FORBIDDEN,
        ProblemType.PAYMENT_NOT_FOUND
    })
    @GetMapping("/{id}/refunds")
    List<RefundResponse> refunds(
            Requester requester, @Parameter(description = "Id of the payment.") @PathVariable UUID id) {
        return switch (payments.refunds(requester, id)) {
            case RefundListing.Listed listed ->
                listed.refunds().stream().map(RefundResponse::from).toList();
            case RefundListing.NotFound notFound ->
                throw new ProblemException(ProblemType.PAYMENT_NOT_FOUND, "Payment " + id + " does not exist");
            case RefundListing.MissingScope missing ->
                throw new ProblemException(ProblemType.FORBIDDEN, "This API key lacks the scope " + missing.scope());
        };
    }

    private Reply refund(Requester requester, UUID id, RefundRequest request) {
        return switch (refunds.refund(requester, id, request.money())) {
            case RefundResult.Refunded refunded ->
                new Reply.Created(refunded.refundId(), RefundResponse.from(refunded));
            case RefundResult.PaymentNotFound notFound ->
                new Reply.Rejected(
                        new ProblemException(ProblemType.PAYMENT_NOT_FOUND, "Payment " + id + " does not exist"));
            case RefundResult.NotTheMerchant notTheMerchant ->
                new Reply.Rejected(
                        new ProblemException(ProblemType.FORBIDDEN, "Only the merchant paid may refund payment " + id));
            case RefundResult.MissingScope missing ->
                new Reply.Rejected(
                        new ProblemException(ProblemType.FORBIDDEN, "This API key lacks the scope " + missing.scope()));
            case RefundResult.NotCaptured notCaptured ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.PAYMENT_NOT_CAPTURED, "Payment " + id + " is " + notCaptured.status()));
            case RefundResult.ExceedsPayment exceeds ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.REFUND_EXCEEDS_PAYMENT,
                        "Payment " + id + " has " + exceeds.left() + " left to refund, the refund asks for "
                                + request.money()));
            case RefundResult.CurrencyMismatch mismatch ->
                new Reply.Rejected(new ProblemException(
                        ProblemType.CURRENCY_MISMATCH,
                        "Payment " + id + " is in " + mismatch.paymentCurrency().getCurrencyCode() + ", the refund in "
                                + mismatch.refundCurrency().getCurrencyCode()));
        };
    }

    private static PaymentView found(PaymentLookup lookup, UUID id) {
        return switch (lookup) {
            case PaymentLookup.Found found -> found.payment();
            case PaymentLookup.NotFound notFound ->
                throw new ProblemException(ProblemType.PAYMENT_NOT_FOUND, "Payment " + id + " does not exist");
            case PaymentLookup.MissingScope missing ->
                throw new ProblemException(ProblemType.FORBIDDEN, "This API key lacks the scope " + missing.scope());
        };
    }

    private static Duration parseWait(String wait) {
        Matcher matcher = WAIT.matcher(wait);
        if (!matcher.matches()) {
            throw new IllegalStateException("wait was validated against " + WAIT_PATTERN + ": " + wait);
        }
        long value = Long.parseLong(matcher.group(1));
        Duration duration = matcher.group(2).equals("s") ? Duration.ofSeconds(value) : Duration.ofMillis(value);
        if (duration.compareTo(MAX_WAIT) > 0) {
            throw new ProblemException(ProblemType.VALIDATION_ERROR, "wait must be at most 5s");
        }
        return duration;
    }
}
