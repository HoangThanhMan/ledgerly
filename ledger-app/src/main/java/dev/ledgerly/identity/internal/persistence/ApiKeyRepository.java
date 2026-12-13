package dev.ledgerly.identity.internal.persistence;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The API keys of merchants. Row-level security shows a transaction only the keys of the merchant it names with
 * {@link #actFor}: every method but {@link #findByPrefix} needs that call first, in the same transaction.
 */
@Repository
public class ApiKeyRepository {

    /** A row of {@code api_keys}, without the hash of its secret. */
    public record ApiKeyRow(
            UUID id,
            String name,
            String prefix,
            List<String> scopes,
            Instant createdAt,
            @Nullable Instant revokedAt) {}

    /**
     * What authenticating a request needs to know about a key. Its hash is only ever read, to compare it with the
     * hash of the presented secret, so the record does not need array equality.
     */
    @SuppressWarnings("ArrayRecordComponent")
    public record KeyForAuthentication(
            UUID id, UUID merchantId, byte[] secretHash, List<String> scopes, boolean revoked) {}

    private static final String COLUMNS = "id, name, prefix, scopes, created_at, revoked_at";

    private final JdbcClient jdbc;

    ApiKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Names the merchant whose keys the current transaction may see and write, until it ends.
     *
     * @throws IllegalStateException outside a transaction, where the setting would end with this one statement
     */
    public void actFor(UUID merchantId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("acting for a merchant needs a transaction");
        }
        jdbc.sql("SELECT set_config('app.merchant_id', :merchant, true)")
                .param("merchant", merchantId.toString())
                .query(String.class)
                .single();
    }

    public ApiKeyRow insert(
            UUID merchantId, String name, String prefix, byte[] secretHash, List<String> scopes, UUID createdBy) {
        return jdbc.sql("""
                        INSERT INTO api_keys (merchant_id, name, prefix, secret_hash, scopes, created_by)
                        VALUES (:merchant, :name, :prefix, :hash, :scopes, :createdBy)
                        RETURNING\s""" + COLUMNS)
                .param("merchant", merchantId)
                .param("name", name)
                .param("prefix", prefix)
                .param("hash", secretHash)
                .param("scopes", scopes.toArray(String[]::new))
                .param("createdBy", createdBy)
                .query(ApiKeyRepository::row)
                .single();
    }

    /** The keys of the merchant the transaction acts for, oldest first. */
    public List<ApiKeyRow> list() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM api_keys ORDER BY created_at, id")
                .query(ApiKeyRepository::row)
                .list();
    }

    /** Revokes a key of the merchant the transaction acts for. A key revoked before stays revoked since then. */
    public Optional<ApiKeyRow> revoke(UUID id) {
        return jdbc.sql("UPDATE api_keys SET revoked_at = coalesce(revoked_at, now()) WHERE id = :id RETURNING "
                        + COLUMNS)
                .param("id", id)
                .query(ApiKeyRepository::row)
                .optional();
    }

    /** The key with this prefix, whichever merchant it belongs to. Needs no merchant: it reads past row security. */
    public Optional<KeyForAuthentication> findByPrefix(String prefix) {
        return jdbc.sql("SELECT id, merchant_id, secret_hash, scopes, revoked_at FROM api_key_for_prefix(:prefix)")
                .param("prefix", prefix)
                .query((rs, row) -> new KeyForAuthentication(
                        rs.getObject("id", UUID.class),
                        rs.getObject("merchant_id", UUID.class),
                        rs.getBytes("secret_hash"),
                        scopes(rs.getArray("scopes")),
                        rs.getObject("revoked_at", OffsetDateTime.class) != null))
                .optional();
    }

    private static ApiKeyRow row(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime revokedAt = rs.getObject("revoked_at", OffsetDateTime.class);
        return new ApiKeyRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("prefix"),
                scopes(rs.getArray("scopes")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                revokedAt == null ? null : revokedAt.toInstant());
    }

    private static List<String> scopes(Array array) throws SQLException {
        return Arrays.asList((String[]) array.getArray());
    }
}
