package dev.ledgerly.ratelimit.internal.application;

import dev.ledgerly.identity.CurrentRequester;
import dev.ledgerly.identity.Merchants;
import dev.ledgerly.identity.Merchants.Plan;
import dev.ledgerly.identity.Requester;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A request made with an API key takes from its merchant's bucket, whichever of the merchant's keys it used: the
 * quota is the merchant's, by its plan. A request made with an access token takes from its user's bucket, whether
 * or not the token acts for a merchant.
 *
 * <p>The plan is read from the database at most once per {@code planCacheTtl} for each merchant, so a change of plan
 * takes effect within that time.
 */
public final class RequesterSubjects implements Subjects {

    /** Past this many merchants the cache is emptied rather than grown. */
    private static final int MAX_CACHED_PLANS = 10_000;

    private record CachedPlan(Plan plan, long expiresAtNanos) {}

    private final CurrentRequester requester;
    private final Merchants merchants;
    private final Map<Plan, Quota> plans;
    private final Quota users;
    private final Duration planCacheTtl;
    private final Map<UUID, CachedPlan> cachedPlans = new ConcurrentHashMap<>();

    public RequesterSubjects(CurrentRequester requester, Merchants merchants, RateLimitProperties properties) {
        for (Plan plan : Plan.values()) {
            if (!properties.plans().containsKey(plan)) {
                throw new IllegalArgumentException("ledgerly.ratelimit.plans has no quota for the plan " + plan);
            }
        }
        this.requester = requester;
        this.merchants = merchants;
        this.plans = Map.copyOf(properties.plans());
        this.users = properties.users();
        this.planCacheTtl = properties.planCacheTtl();
    }

    @Override
    public Optional<Subject> current() {
        return requester.get().map(who -> switch (who) {
            case Requester.MerchantKey key ->
                new Subject("merchant:" + key.merchantId(), quotaOf(planOf(key.merchantId())), "merchant");
            case Requester.User user -> new Subject("user:" + user.caller().userId(), users, "user");
        });
    }

    private Quota quotaOf(Plan plan) {
        return Objects.requireNonNull(plans.get(plan), "checked in the constructor");
    }

    private Plan planOf(UUID merchantId) {
        long now = System.nanoTime();
        CachedPlan cached = cachedPlans.get(merchantId);
        if (cached != null && now - cached.expiresAtNanos() < 0) {
            return cached.plan();
        }
        // A key's merchant exists while the key does; FREE is only a fallback if it was removed meanwhile.
        Plan plan = merchants.find(merchantId).map(Merchants.Merchant::plan).orElse(Plan.FREE);
        if (cachedPlans.size() >= MAX_CACHED_PLANS) {
            cachedPlans.clear();
        }
        cachedPlans.put(merchantId, new CachedPlan(plan, now + planCacheTtl.toNanos()));
        return plan;
    }
}
