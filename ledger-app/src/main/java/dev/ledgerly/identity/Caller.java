package dev.ledgerly.identity;

import java.util.Arrays;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The signed-in user a request is made by, as its access token says. A request handler gets it by declaring a
 * parameter of this type. A token got from {@code /v1/auth/switch-merchant} also acts for a merchant.
 */
public record Caller(UUID userId, Role role, @Nullable Acting acting) {

    /** A caller whose token acts for no merchant. */
    public Caller(UUID userId, Role role) {
        this(userId, role, null);
    }

    /** The merchant a token acts for, and the caller's role in it when the token was issued. */
    public record Acting(UUID merchantId, MemberRole role) {}

    /** Whether the token acts for this merchant, in one of the given roles. */
    public boolean actsFor(UUID merchantId, MemberRole... roles) {
        return acting != null
                && acting.merchantId().equals(merchantId)
                && Arrays.asList(roles).contains(acting.role());
    }
}
