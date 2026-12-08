/**
 * Notifications: tells the owner of the receiving wallet about each transfer. It reads the transfer events from
 * Kafka, once per event however often one is delivered, and runs only in the worker role.
 *
 * <p>The module has no public API. Everything under {@code internal} is private to it.
 */
@NullMarked
package dev.ledgerly.notifications;

import org.jspecify.annotations.NullMarked;
