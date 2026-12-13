package dev.ledgerly.identity.internal.application;

import dev.ledgerly.identity.Caller;
import dev.ledgerly.identity.Caller.Acting;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.internal.persistence.InvitationRepository;
import dev.ledgerly.identity.internal.persistence.InvitationRepository.InvitationRow;
import dev.ledgerly.identity.internal.persistence.MerchantRepository;
import dev.ledgerly.identity.internal.persistence.MerchantRepository.MemberRow;
import dev.ledgerly.identity.internal.persistence.MerchantRepository.MerchantRow;
import dev.ledgerly.ledger.LedgerApi;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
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

    public sealed interface InviteResult {
        record Invited(InvitationRow invitation) implements InviteResult {}

        /** The email has an invitation to the merchant that can still be accepted. */
        record AlreadyInvited() implements InviteResult {}

        /** A member of the merchant signs in with the email. The owner sees the members' emails anyway. */
        record AlreadyMember() implements InviteResult {}
    }

    public sealed interface AcceptResult {
        record Accepted(Membership membership) implements AcceptResult {}

        /** No invitation with this id is addressed to the user and can still be accepted. */
        record NotFound() implements AcceptResult {}

        /** The user is a member already; the invitation is used up, and their role stays as it was. */
        record AlreadyMember() implements AcceptResult {}
    }

    public enum RemoveMemberResult {
        REMOVED,
        NOT_A_MEMBER,
        LAST_OWNER
    }

    private static final Currency PAYOUT_CURRENCY = Currency.getInstance("VND");

    private final MerchantRepository merchants;
    private final InvitationRepository invitations;
    private final LedgerApi ledger;
    private final JwtIssuer tokens;
    private final Duration invitationTtl;

    MerchantService(
            MerchantRepository merchants,
            InvitationRepository invitations,
            LedgerApi ledger,
            JwtIssuer tokens,
            @Value("${ledgerly.merchants.invitation-ttl:7d}") Duration invitationTtl) {
        this.merchants = merchants;
        this.invitations = invitations;
        this.ledger = ledger;
        this.tokens = tokens;
        this.invitationTtl = invitationTtl;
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

    /**
     * Invites an email to join the merchant with the role. Whether anyone has signed up with the email is never
     * looked up, so the answer is the same either way: the user with that email, now or once they sign up, sees the
     * invitation and accepts it.
     */
    @Transactional
    public InviteResult invite(UUID merchantId, UUID invitedBy, String email, MemberRole role) {
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        if (merchants.hasMemberWithEmail(merchantId, normalized)) {
            return new InviteResult.AlreadyMember();
        }
        return invitations
                .insert(merchantId, normalized, role, invitedBy, Instant.now().plus(invitationTtl))
                .<InviteResult>map(InviteResult.Invited::new)
                .orElseGet(InviteResult.AlreadyInvited::new);
    }

    /** The merchant's invitations that can still be accepted, oldest first. */
    @Transactional(readOnly = true)
    public List<InvitationRow> invitations(UUID merchantId) {
        return invitations.pendingOf(merchantId);
    }

    /** Takes back an invitation of the merchant. Returns whether the merchant had it. */
    @Transactional
    public boolean revokeInvitation(UUID merchantId, UUID invitationId) {
        return invitations.delete(merchantId, invitationId);
    }

    /** The invitations addressed to the user's email that can still be accepted, oldest first. */
    @Transactional(readOnly = true)
    public List<InvitationRow> invitationsFor(UUID userId) {
        return invitations.pendingFor(userId);
    }

    /** Makes the user a member, with the role of the invitation, which is used up. */
    @Transactional
    public AcceptResult accept(UUID userId, UUID invitationId) {
        Optional<InvitationRow> taken = invitations.take(invitationId, userId);
        if (taken.isEmpty()) {
            return new AcceptResult.NotFound();
        }
        InvitationRow invitation = taken.get();
        if (!merchants.insertMemberIfAbsent(invitation.merchantId(), userId, invitation.role())) {
            return new AcceptResult.AlreadyMember();
        }
        MerchantView merchant = merchants
                .find(invitation.merchantId())
                .map(MerchantService::view)
                .orElseThrow();
        return new AcceptResult.Accepted(new Membership(merchant, invitation.role()));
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
