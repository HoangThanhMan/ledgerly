package dev.ledgerly.identity.internal.persistence;

import dev.ledgerly.identity.MemberRole;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class InvitationRepository {

    /** An invitation to join a merchant, with the merchant's name. Emails are stored in lower case. */
    public record InvitationRow(
            UUID id,
            UUID merchantId,
            String merchantName,
            String email,
            MemberRole role,
            Instant createdAt,
            Instant expiresAt) {}

    private static final String SELECT = "SELECT i.id, i.merchant_id, m.name AS merchant_name, i.email, i.role,"
            + " i.created_at, i.expires_at FROM merchant_invitations i JOIN merchants m ON m.id = i.merchant_id";

    private final JdbcClient jdbc;

    InvitationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Invites the email to the merchant, replacing an invitation of the same email that has expired.
     *
     * @return the invitation, or empty if the email has a pending invitation to the merchant already
     */
    public Optional<InvitationRow> insert(
            UUID merchantId, String email, MemberRole role, UUID invitedBy, Instant expiresAt) {
        jdbc.sql("DELETE FROM merchant_invitations WHERE merchant_id = :merchant AND email = :email"
                        + " AND expires_at <= now()")
                .param("merchant", merchantId)
                .param("email", email)
                .update();
        Optional<UUID> id = jdbc.sql("INSERT INTO merchant_invitations (merchant_id, email, role, invited_by,"
                        + " expires_at) VALUES (:merchant, :email, :role, :by, :expires)"
                        + " ON CONFLICT (merchant_id, email) DO NOTHING RETURNING id")
                .param("merchant", merchantId)
                .param("email", email)
                .param("role", role.name())
                .param("by", invitedBy)
                .param("expires", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .query(UUID.class)
                .optional();
        return id.map(invitation -> jdbc.sql(SELECT + " WHERE i.id = :id")
                .param("id", invitation)
                .query(InvitationRepository::row)
                .single());
    }

    /** The invitations of the merchant that can still be accepted, oldest first. */
    public List<InvitationRow> pendingOf(UUID merchantId) {
        return jdbc.sql(SELECT + " WHERE i.merchant_id = :merchant AND i.expires_at > now() ORDER BY i.id")
                .param("merchant", merchantId)
                .query(InvitationRepository::row)
                .list();
    }

    /** The invitations addressed to the user's email that can still be accepted, oldest first. */
    public List<InvitationRow> pendingFor(UUID userId) {
        return jdbc.sql(SELECT + " JOIN users u ON u.email = i.email WHERE u.id = :user AND i.expires_at > now()"
                        + " ORDER BY i.id")
                .param("user", userId)
                .query(InvitationRepository::row)
                .list();
    }

    /**
     * Takes the invitation away, if it is addressed to the user's email and can still be accepted.
     *
     * @return the invitation taken, to make the user a member in the same transaction
     */
    public Optional<InvitationRow> take(UUID invitationId, UUID userId) {
        return jdbc.sql("""
                        WITH taken AS (
                            DELETE FROM merchant_invitations i USING users u
                            WHERE i.id = :id AND u.id = :user AND u.email = i.email AND i.expires_at > now()
                            RETURNING i.*)
                        SELECT t.id, t.merchant_id, m.name AS merchant_name, t.email, t.role, t.created_at,
                               t.expires_at
                        FROM taken t JOIN merchants m ON m.id = t.merchant_id
                        """)
                .param("id", invitationId)
                .param("user", userId)
                .query(InvitationRepository::row)
                .optional();
    }

    /** Deletes an invitation of the merchant. Returns whether the merchant had it. */
    public boolean delete(UUID merchantId, UUID invitationId) {
        return jdbc.sql("DELETE FROM merchant_invitations WHERE id = :id AND merchant_id = :merchant")
                        .param("id", invitationId)
                        .param("merchant", merchantId)
                        .update()
                == 1;
    }

    private static InvitationRow row(ResultSet rs, int rowNum) throws SQLException {
        return new InvitationRow(
                rs.getObject("id", UUID.class),
                rs.getObject("merchant_id", UUID.class),
                rs.getString("merchant_name"),
                rs.getString("email"),
                MemberRole.valueOf(rs.getString("role")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("expires_at", OffsetDateTime.class).toInstant());
    }
}
