package dev.ledgerly.ledger;

public enum TransactionType {
    TRANSFER,
    DEPOSIT,
    /** No longer written: ticket sales were removed. Kept so that the history of wallets that took part reads. */
    TICKET_PURCHASE
}
