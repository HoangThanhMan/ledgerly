package dev.ledgerly.ratelimit.internal.application;

import java.util.Optional;

/** Whose bucket the current request takes from. Empty for a request that is not authenticated. */
@FunctionalInterface
public interface Subjects {

    Optional<Subject> current();
}
