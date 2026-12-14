package dev.ledgerly.shared.problem;

import java.net.URI;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** The problem types of the API. */
public enum ProblemType {
    VALIDATION_ERROR(
            HttpStatus.BAD_REQUEST,
            "validation-error",
            "Request is not valid",
            "The body, a parameter or a header is missing or malformed. Nothing was done, and an Idempotency-Key"
                    + " sent with the request was not used up."),
    WALLET_NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "wallet-not-found",
            "Wallet not found",
            "No wallet has this id. System accounts are not wallets."),
    TRANSFER_NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "transfer-not-found",
            "Transfer not found",
            "No transfer has this id. The id of a deposit is not the id of a transfer."),
    IDEMPOTENCY_IN_PROGRESS(
            HttpStatus.CONFLICT,
            "idempotency-in-progress",
            "Request with this Idempotency-Key is still in progress",
            "An earlier request with the same Idempotency-Key has not finished. Wait for the time in Retry-After,"
                    + " then send the request again with the same key."),
    IDEMPOTENCY_KEY_REUSED(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "idempotency-key-reused",
            "Idempotency-Key was already used with a different request",
            "The Idempotency-Key was first sent with another method, path or body. Use a new key for every"
                    + " operation."),
    UNAUTHENTICATED(
            HttpStatus.UNAUTHORIZED,
            "unauthenticated",
            "Authentication required",
            "The request has no access token, or its token is expired or invalid, or its API key is unknown,"
                    + " revoked or wrong. Sign in at /v1/auth/login and send the token as Authorization: Bearer"
                    + " <token>, or send a merchant's key as Authorization: ApiKey <key>."),
    INVALID_CREDENTIALS(
            HttpStatus.UNAUTHORIZED,
            "invalid-credentials",
            "Email or password is wrong",
            "No user has this email, or the password does not match. The two cases get the same answer."),
    FORBIDDEN(
            HttpStatus.FORBIDDEN,
            "forbidden",
            "Not allowed",
            "The caller is signed in but may not do this: an API key outside the endpoints meant for keys, a staff"
                    + " member where only an owner may act, anyone but an operator changing a plan, or a customer"
                    + " depositing where only operators may."),
    WRONG_MERCHANT(
            HttpStatus.FORBIDDEN,
            "wrong-merchant",
            "Token does not act for this merchant",
            "The access token acts for another merchant, or for none. Get a token that acts for this one from"
                    + " /v1/auth/switch-merchant. The answer is the same whether or not the merchant exists."),
    MERCHANT_NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "merchant-not-found",
            "Merchant not found",
            "No merchant has this id, or the caller is not one of its members. The two cases get the same answer."),
    MEMBER_NOT_FOUND(
            HttpStatus.NOT_FOUND, "member-not-found", "Member not found", "The user is not a member of this merchant."),
    ALREADY_MEMBER(
            HttpStatus.CONFLICT,
            "already-member",
            "User is already a member",
            "The user is a member of this merchant already. Remove them first to give them another role."),
    ALREADY_INVITED(
            HttpStatus.CONFLICT,
            "already-invited",
            "Email is already invited",
            "The email has an invitation to this merchant that has not expired. Revoke it first to invite the email"
                    + " with another role."),
    INVITATION_NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "invitation-not-found",
            "Invitation not found",
            "No invitation with this id is pending: it never existed, is addressed to someone else, has expired, or"
                    + " was accepted or revoked."),
    LAST_OWNER(
            HttpStatus.CONFLICT,
            "last-owner",
            "Merchant would have no owner",
            "The last owner of a merchant cannot be removed. Add another owner first."),
    API_KEY_NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "api-key-not-found",
            "API key not found",
            "This merchant has no API key with this id."),
    PAYMENT_NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "payment-not-found",
            "Payment not found",
            "No payment has this id, or the caller may not see it: only the customer who paid, the merchant paid"
                    + " and platform operators may. The two cases get the same answer."),
    PAYMENT_NOT_IN_REVIEW(
            HttpStatus.CONFLICT,
            "payment-not-in-review",
            "Payment is not waiting for review",
            "Only a payment in review can be approved or declined by an operator. This one was decided already, or"
                    + " is still being screened."),
    PAYMENT_NOT_CAPTURED(
            HttpStatus.CONFLICT,
            "payment-not-captured",
            "Payment was not captured",
            "Only a captured payment can be refunded. This one is still waiting for its decision, or was declined and"
                    + " its money is already back in the wallet."),
    REFUND_EXCEEDS_PAYMENT(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "refund-exceeds-payment",
            "Refund exceeds what is left of the payment",
            "The refunds of a payment may not add up to more than its amount. No money moved. The rejection is"
                    + " stored under the Idempotency-Key, so a new attempt needs a new key."),
    INSUFFICIENT_FUNDS(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "insufficient-funds",
            "Insufficient funds",
            "The source wallet holds less than the amount. No money moved. The rejection is stored under the"
                    + " Idempotency-Key, so a new attempt needs a new key."),
    SAME_ACCOUNT_TRANSFER(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "same-account-transfer",
            "Source and target wallet are the same",
            "The source and the target of a transfer are the same wallet."),
    CURRENCY_MISMATCH(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "currency-mismatch",
            "Currency does not match the wallet",
            "The currency of the request is not the currency of a wallet it names."),
    BALANCE_LIMIT_EXCEEDED(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "balance-limit-exceeded",
            "Balance limit exceeded",
            "The amount would take a balance past the largest value the ledger can hold. No money moved."),
    UNSUPPORTED_CURRENCY(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "unsupported-currency",
            "Currency is not supported",
            "Wallets cannot be opened in this currency. Only VND is supported."),
    RATE_LIMITED(
            HttpStatus.TOO_MANY_REQUESTS,
            "rate-limited",
            "Too many requests",
            "The merchant (for a request with an API key) or the user (for a request with an access token) sent more"
                    + " requests than its quota allows. Nothing was done, and an Idempotency-Key sent with the request"
                    + " was not used up. Wait for the time in Retry-After, then send the request again. Responses to"
                    + " limited requests carry RateLimit-Limit (the most requests at once), RateLimit-Remaining and"
                    + " RateLimit-Reset (seconds until the full quota is back)."),
    INTERNAL_ERROR(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "internal-error",
            "Internal error",
            "Something unexpected failed. The cause is in the server log, not in the response. A request that"
                    + " moves money was rolled back and may be retried with the same Idempotency-Key."),
    OVERLOADED(
            HttpStatus.SERVICE_UNAVAILABLE,
            "overloaded",
            "Service is overloaded",
            "The request could not get the locks it needs in time. Nothing was done. Wait for the time in"
                    + " Retry-After, then send the request again with the same Idempotency-Key.");

    private final HttpStatus status;
    private final URI uri;
    private final String slug;
    private final String title;
    private final String description;

    ProblemType(HttpStatus status, String slug, String title, String description) {
        this.status = status;
        this.uri = URI.create("/problems/" + slug);
        this.slug = slug;
        this.title = title;
        this.description = description;
    }

    public HttpStatus status() {
        return status;
    }

    /** The {@code type} member of the problem: a relative URI that identifies the problem type. */
    public URI uri() {
        return uri;
    }

    /** The last segment of {@link #uri()}: a short name for the problem type. */
    public String slug() {
        return slug;
    }

    public String title() {
        return title;
    }

    /** When the problem occurs and what a client should do about it, for the API documentation. */
    public String description() {
        return description;
    }

    /** A problem of this type. Its {@code instance} is left for whoever knows the request path. */
    public ProblemDetail toProblemDetail(@Nullable String detail) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setType(uri);
        problem.setTitle(title);
        problem.setDetail(detail);
        return problem;
    }
}
