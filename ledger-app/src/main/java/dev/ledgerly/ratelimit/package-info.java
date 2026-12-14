/**
 * Request rate limits of the api role: a token bucket per merchant (requests made with an API key) or per user
 * (requests made with an access token), kept in Redis so that every api instance draws from the same bucket.
 *
 * <p>The limit protects the platform; it never decides a payment. When Redis fails or hangs, requests go through
 * unlimited, counted by {@code ledgerly.ratelimit.bypassed}, and a circuit breaker stops asking Redis until it
 * answers again.
 *
 * <p>The module has no public API. Everything under {@code internal} is private to it.
 */
@NullMarked
package dev.ledgerly.ratelimit;

import org.jspecify.annotations.NullMarked;
