package dev.ledgerly.ledger;

public enum AccountType {
    USER_WALLET,
    /** Counterpart of money entering or leaving the system. May be allowed to go negative. */
    SYSTEM,
    /** The money of a merchant, which it is paid out from. Belongs to the merchant, not to a user. */
    MERCHANT_PAYOUT
}
