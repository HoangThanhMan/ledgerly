package dev.ledgerly.ratelimit.internal.application;

import java.time.Duration;

/**
 * When to stop asking the store and for how long.
 *
 * @param failureRatePercent the share of failed calls, among the last {@code window}, that opens the circuit
 * @param window how many of the last calls the failure rate is taken over
 * @param minimumCalls how many calls must have been made before the failure rate counts
 * @param openFor how long the open circuit lets requests through without asking the store
 * @param trialCalls how many calls, after that, test whether the store answers again
 */
public record CircuitBreakerSettings(
        int failureRatePercent, int window, int minimumCalls, Duration openFor, int trialCalls) {}
