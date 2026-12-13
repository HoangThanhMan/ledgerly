/**
 * Payments: a customer pays a merchant from a wallet. The money is held, the payment is decided, then the hold is
 * captured into the merchant's clearing account or released. This module alone changes a payment's status.
 *
 * <p>The public API lives at the package root. Everything under {@code internal} is private to the module.
 */
@NullMarked
package dev.ledgerly.payments;

import org.jspecify.annotations.NullMarked;
