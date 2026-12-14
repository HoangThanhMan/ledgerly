package dev.ledgerly.ratelimit.internal.application;

/**
 * Whose bucket a request takes from.
 *
 * @param key the bucket's key, such as {@code merchant:<id>} or {@code user:<id>}
 * @param quota the quota of that merchant's plan, or of users
 * @param kind {@code merchant} or {@code user}, for the message of a refusal
 */
public record Subject(String key, Quota quota, String kind) {}
