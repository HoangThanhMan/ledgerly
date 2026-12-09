package dev.ledgerly.identity;

/** What a user may do on the platform. */
public enum Role {
    /** Uses their own wallets, and acts for the merchants they are a member of. */
    CUSTOMER,
    /** An operator of the platform: changes the plans of merchants. Granted in the database only, never by the API. */
    OPS
}
