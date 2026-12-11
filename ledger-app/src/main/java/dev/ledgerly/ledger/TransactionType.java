package dev.ledgerly.ledger;

public enum TransactionType {
    TRANSFER,
    DEPOSIT,
    /** A customer's held money paid to a merchant's clearing account. */
    PAYMENT_CAPTURE,
    /** Money a merchant gives back on a captured payment, from its clearing account to the customer's wallet. */
    REFUND,
    /** No longer written: ticket sales were removed. Kept so that the history of wallets that took part reads. */
    TICKET_PURCHASE
}
