package dev.ledgerly.identity.internal.application;

import dev.ledgerly.identity.internal.persistence.ApiKeyRepository;
import dev.ledgerly.identity.internal.persistence.ApiKeyRepository.ApiKeyRow;
import dev.ledgerly.identity.internal.persistence.ApiKeyRepository.KeyForAuthentication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API keys of merchants: {@code ldg_<prefix>_<secret>}. The prefix finds the key and may be shown; the secret is 32
 * random bytes, shown once when the key is created and kept only as its SHA-256 hash. A hash this fast is enough for
 * a secret this long: there is nothing to guess.
 */
@Service
public class ApiKeyService {

    /** What a key may be used for. The endpoints that check them come with payments. */
    public static final Set<String> SCOPES = Set.of("payments:read", "payments:write");

    public record CreatedKey(ApiKeyRow key, String secretKey) {}

    /** The merchant a request authenticated by an API key acts for, and the key. */
    public record KeyHolder(UUID merchantId, UUID keyId, List<String> scopes) {}

    private static final Pattern FORMAT = Pattern.compile("ldg_([a-z0-9]{8})_([A-Za-z0-9_-]{43})");
    private static final char[] PREFIX_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    /** Compared against when no key has the prefix, so an unknown key costs the same work as a wrong secret. */
    private static final byte[] NO_KEY = sha256("no key has this secret");

    private final ApiKeyRepository keys;
    private final SecureRandom random = new SecureRandom();

    ApiKeyService(ApiKeyRepository keys) {
        this.keys = keys;
    }

    @Transactional
    public CreatedKey create(UUID merchantId, String name, List<String> scopes, UUID createdBy) {
        String prefix = prefix();
        byte[] secretBytes = new byte[32];
        random.nextBytes(secretBytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes);
        keys.actFor(merchantId);
        ApiKeyRow row = keys.insert(merchantId, name.strip(), prefix, sha256(secret), List.copyOf(scopes), createdBy);
        return new CreatedKey(row, "ldg_" + prefix + "_" + secret);
    }

    @Transactional(readOnly = true)
    public List<ApiKeyRow> list(UUID merchantId) {
        keys.actFor(merchantId);
        return keys.list();
    }

    /** Revokes a key of the merchant. Requests that use it are refused from the moment this commits. */
    @Transactional
    public Optional<ApiKeyRow> revoke(UUID merchantId, UUID keyId) {
        keys.actFor(merchantId);
        return keys.revoke(keyId);
    }

    /**
     * Who a presented key belongs to, if it is a valid key that has not been revoked. An unknown prefix, a wrong
     * secret and a revoked key all give nothing, after the same hashing and comparison.
     */
    public Optional<KeyHolder> authenticate(String presented) {
        Matcher parts = FORMAT.matcher(presented);
        String prefix = parts.matches() ? parts.group(1) : "";
        String secret = parts.matches() ? parts.group(2) : presented;
        Optional<KeyForAuthentication> key = prefix.isEmpty() ? Optional.empty() : keys.findByPrefix(prefix);
        byte[] expected = key.map(KeyForAuthentication::secretHash).orElse(NO_KEY);
        boolean matches = MessageDigest.isEqual(sha256(secret), expected);
        return key.filter(found -> matches && !found.revoked())
                .map(found -> new KeyHolder(found.merchantId(), found.id(), found.scopes()));
    }

    private String prefix() {
        char[] prefix = new char[8];
        for (int i = 0; i < prefix.length; i++) {
            prefix[i] = PREFIX_ALPHABET[random.nextInt(PREFIX_ALPHABET.length)];
        }
        return new String(prefix);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
    }
}
