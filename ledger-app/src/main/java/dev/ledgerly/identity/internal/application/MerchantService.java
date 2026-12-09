package dev.ledgerly.identity.internal.application;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.Caller.Acting;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.internal.persistence.MerchantRepository;
import dev.ledgerly.identity.internal.persistence.MerchantRepository.MemberRow;
import dev.ledgerly.identity.internal.persistence.MerchantRepository.MerchantRow;
import dev.ledgerly.identity.internal.persistence.UserRepository;
import dev.ledgerly.ledger.LedgerApi;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Merchants and who acts for them. Who may call what is the caller's business: these methods check membership only
 * where it decides the answer, as for switching merchants.
 */
@Service
public class MerchantService {

    /** The plans a merchant can be on. */
    public enum Plan {
        FREE,
        PRO
    }

    public record MerchantView(UUID id, String name, Plan plan, UUID payoutAccountId, java.time.Instant createdAt) {}

    public record Membership(MerchantView merchant, MemberRole role) {}

    public sealed interface AddMemberResult {
        record Added(MemberRow member) implements AddMemberResult {}

        record UnknownUser() implements AddMemberResult {}

        record AlreadyMember() implements AddMemberResult {}
    }

    public enum RemoveMemberResult {
        REMOVED,
        NOT_A_MEMBER,
        LAST_OWNER
    }

    private static final Currency PAYOUT_CURRENCY = Currency.getInstance("VND");

    private final MerchantRepository merchants;
    private final UserRepository users;
    private final LedgerApi ledger;
    private final JwtIssuer tokens;

    MerchantService(MerchantRepository merchants, UserRepository users, LedgerApi ledger, JwtIssuer tokens) {
        this.merchants = merchants;
        this.users = users;
        this.ledger = ledger;
        this.tokens = tokens;
    }

    /** Creates a merchant, with its payout account, and makes the user its owner. */
    @Transactional
    public Membership create(UUID ownerId, String name) {
        UUID payout = ledger.openMerchantPayoutAccount(PAYOUT_CURRENCY).id();
        MerchantRow merchant = merchants.insert(name.strip(), payout);
        merchants.insertMember(merchant.id(), ownerId, MemberRole.OWNER);
        return new Membership(view(merchant), MemberRole.OWNER);
    }

    @Transactional(readOnly = true)
    public List<Membership> membershipsOf(UUID userId) {
        return merchants.membershipsOf(userId).stream()
                .map(row -> new Membership(view(row.merchant()), row.role()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<MerchantView> find(UUID merchantId) {
        return merchants.find(merchantId).map(MerchantService::view);
    }

    /**
     * A token of the caller that acts for the merchant, if they are one of its members. It carries the role they have
     * there now.
     */
    @Transactional(readOnly = true)
    public Optional<String> tokenActingFor(Caller caller, UUID merchantId) {
        return merchants
                .roleOf(merchantId, caller.userId())
                .map(role -> tokens.issue(caller.userId(), caller.role(), new Acting(merchantId, role)));
    }

    @Transactional(readOnly = true)
    public List<MemberRow> members(UUID merchantId) {
        return merchants.members(merchantId);
    }

    @Transactional
    public AddMemberResult addMember(UUID merchantId, String email, MemberRole role) {
        var user = users.findByEmail(email.strip().toLowerCase(Locale.ROOT));
        if (user.isEmpty()) {
            return new AddMemberResult.UnknownUser();
        }
        try {
            return new AddMemberResult.Added(
                    merchants.insertMember(merchantId, user.get().id(), role));
        } catch (DuplicateKeyException e) {
            return new AddMemberResult.AlreadyMember();
        }
    }

    @Transactional
    public RemoveMemberResult removeMember(UUID merchantId, UUID userId) {
        List<UUID> owners = merchants.lockOwners(merchantId);
        if (owners.equals(List.of(userId))) {
            return RemoveMemberResult.LAST_OWNER;
        }
        return merchants.deleteMember(merchantId, userId)
                ? RemoveMemberResult.REMOVED
                : RemoveMemberResult.NOT_A_MEMBER;
    }

    @Transactional
    public Optional<MerchantView> changePlan(UUID merchantId, Plan plan) {
        return merchants.updatePlan(merchantId, plan.name()).map(MerchantService::view);
    }

    private static MerchantView view(MerchantRow row) {
        return new MerchantView(row.id(), row.name(), Plan.valueOf(row.plan()), row.payoutAccountId(), row.createdAt());
    }
}
