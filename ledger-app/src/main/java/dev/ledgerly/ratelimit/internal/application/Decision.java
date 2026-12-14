package dev.ledgerly.ratelimit.internal.application;

import java.time.Duration;

/**
 * What the bucket said about one request.
 *
 * @param allowed whether the request took a token and may go on
 * @param remaining whole tokens left in the bucket after this request
 * @param retryAfter until the next whole token, when the request was refused; zero otherwise
 * @param untilFull until the bucket is full again, if nothing more is taken
 */
public record Decision(boolean allowed, long remaining, Duration retryAfter, Duration untilFull) {}
