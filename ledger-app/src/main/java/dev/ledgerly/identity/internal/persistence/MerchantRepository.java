package dev.ledgerly.identity.internal.persistence;

import dev.ledgerly.identity.MemberRole;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Merchants and their members. Neither table is merchant-scoped by the database: the callers check membership. */
@Repository
public class MerchantRepository {

    /** A row of {@code merchants}. */
    public record MerchantRow(UUID id, String name, String plan, UUID payoutAccountId, Instant createdAt) {}

    /** A merchant together with the role one user has in it. */
    public record MembershipRow(MerchantRow merchant, MemberRole role) {}

    /** A member of a merchant. */
    public record MemberRow(UUID userId, String email, MemberRole role, Instant since) {}

    private static final String COLUMNS = "m.id, m.name, m.plan, m.payout_account_id, m.created_at";

    private final JdbcClient jdbc;

    MerchantRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public MerchantRow insert(String name, UUID payoutAccountId) {
        return jdbc.sql("INSERT INTO merchants AS m (name, payout_account_id) VALUES (:name, :payout) RETURNING "
                        + COLUMNS)
                .param("name", name)
                .param("payout", payoutAccountId)
                .query(MerchantRepository::merchant)
                .single();
    }

    public Optional<MerchantRow> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM merchants m WHERE m.id = :id")
                .param("id", id)
                .query(MerchantRepository::merchant)
                .optional();
    }

    /** The merchants with these ids, in no particular order. */
    public List<MerchantRow> findAll(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM merchants m WHERE m.id IN (:ids)")
                .param("ids", ids)
                .query(MerchantRepository::merchant)
                .list();
    }

    public Optional<MerchantRow> updatePlan(UUID id, String plan) {
        return jdbc.sql("UPDATE merchants AS m SET plan = :plan WHERE m.id = :id RETURNING " + COLUMNS)
                .param("id", id)
                .param("plan", plan)
                .query(MerchantRepository::merchant)
                .optional();
    }

    /** The merchants a user is a member of, oldest membership first. */
    public List<MembershipRow> membershipsOf(UUID userId) {
        return jdbc.sql("SELECT " + COLUMNS + ", ms.role FROM memberships ms JOIN merchants m ON m.id = ms.merchant_id"
                        + " WHERE ms.user_id = :user ORDER BY ms.created_at, m.id")
                .param("user", userId)
                .query((rs, row) -> new MembershipRow(merchant(rs, row), MemberRole.valueOf(rs.getString("role"))))
                .list();
    }

    public Optional<MemberRole> roleOf(UUID merchantId, UUID userId) {
        return jdbc.sql("SELECT role FROM memberships WHERE merchant_id = :merchant AND user_id = :user")
                .param("merchant", merchantId)
                .param("user", userId)
                .query((rs, row) -> MemberRole.valueOf(rs.getString("role")))
                .optional();
    }

    /**
     * Makes a user a member of the merchant.
     *
     * @throws DuplicateKeyException if the user is a member already
     */
    public MemberRow insertMember(UUID merchantId, UUID userId, MemberRole role) {
        return jdbc.sql("""
                        WITH added AS (
                            INSERT INTO memberships (merchant_id, user_id, role) VALUES (:merchant, :user, :role)
                            RETURNING user_id, role, created_at)
                        SELECT added.user_id, u.email, added.role, added.created_at
                        FROM added JOIN users u ON u.id = added.user_id
                        """)
                .param("merchant", merchantId)
                .param("user", userId)
                .param("role", role.name())
                .query(MerchantRepository::member)
                .single();
    }

    /**
     * Makes a user a member of the merchant, unless they are one already: then their role stays as it is.
     *
     * @return whether the user was added
     */
    public boolean insertMemberIfAbsent(UUID merchantId, UUID userId, MemberRole role) {
        return jdbc.sql("INSERT INTO memberships (merchant_id, user_id, role) VALUES (:merchant, :user, :role)"
                                + " ON CONFLICT (merchant_id, user_id) DO NOTHING")
                        .param("merchant", merchantId)
                        .param("user", userId)
                        .param("role", role.name())
                        .update()
                == 1;
    }

    /** Whether a member of the merchant signs in with this email, which must be in lower case. */
    public boolean hasMemberWithEmail(UUID merchantId, String email) {
        return jdbc.sql("SELECT EXISTS (SELECT FROM memberships ms JOIN users u ON u.id = ms.user_id"
                        + " WHERE ms.merchant_id = :merchant AND u.email = :email)")
                .param("merchant", merchantId)
                .param("email", email)
                .query(Boolean.class)
                .single();
    }

    public List<MemberRow> members(UUID merchantId) {
        return jdbc.sql("""
                        SELECT ms.user_id, u.email, ms.role, ms.created_at
                        FROM memberships ms JOIN users u ON u.id = ms.user_id
                        WHERE ms.merchant_id = :merchant
                        ORDER BY ms.created_at, ms.user_id
                        """)
                .param("merchant", merchantId)
                .query(MerchantRepository::member)
                .list();
    }

    /**
     * The owners of a merchant, locked until the transaction ends: two owners removing each other at once must not
     * both see the other one left.
     */
    public List<UUID> lockOwners(UUID merchantId) {
        return jdbc.sql("SELECT user_id FROM memberships WHERE merchant_id = :merchant AND role = 'OWNER'"
                        + " ORDER BY user_id FOR UPDATE")
                .param("merchant", merchantId)
                .query((rs, row) -> rs.getObject("user_id", UUID.class))
                .list();
    }

    public boolean deleteMember(UUID merchantId, UUID userId) {
        return jdbc.sql("DELETE FROM memberships WHERE merchant_id = :merchant AND user_id = :user")
                        .param("merchant", merchantId)
                        .param("user", userId)
                        .update()
                == 1;
    }

    private static MerchantRow merchant(ResultSet rs, int rowNum) throws SQLException {
        return new MerchantRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("plan"),
                rs.getObject("payout_account_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static MemberRow member(ResultSet rs, int rowNum) throws SQLException {
        return new MemberRow(
                rs.getObject("user_id", UUID.class),
                rs.getString("email"),
                MemberRole.valueOf(rs.getString("role")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
