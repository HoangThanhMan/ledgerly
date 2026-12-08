/**
 * Which roles this instance runs. Every instance runs the same image; {@code ledgerly.roles} ({@code LEDGERLY_ROLES})
 * says whether it serves the API ({@code api}), does the background work ({@code worker}), or both, the default.
 * Beans that belong to one role carry {@link dev.ledgerly.shared.runtime.RunsIn}.
 */
@NullMarked
package dev.ledgerly.shared.runtime;

import org.jspecify.annotations.NullMarked;
