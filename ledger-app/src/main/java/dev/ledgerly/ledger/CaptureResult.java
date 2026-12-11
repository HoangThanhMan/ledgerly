package dev.ledgerly.ledger;

import java.time.Instant;
import java.util.UUID;

/** Outcome of capturing a hold. Unless the hold was captured, nothing changed. */
public sealed interface CaptureResult {

    /** The hold is closed and the money moved, in the ledger transaction with this id. */
    record Captured(UUID transactionId, Instant createdAt) implements CaptureResult {}

    /** The hold was already captured or released. A second decision on the same hold has no effect. */
    record HoldNotActive(UUID reference) implements CaptureResult {}

    /** The postings could not be applied, for example because the receiving account does not exist. */
    record Rejected(PostingResult.Rejected reason) implements CaptureResult {}
}
