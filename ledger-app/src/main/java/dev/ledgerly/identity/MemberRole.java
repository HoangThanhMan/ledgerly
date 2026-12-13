package dev.ledgerly.identity;

/** What a member may do for a merchant. */
public enum MemberRole {
    /** Manages the merchant: its members and its API keys. */
    OWNER,
    /** Sees the merchant's data, changes nothing. */
    STAFF
}
