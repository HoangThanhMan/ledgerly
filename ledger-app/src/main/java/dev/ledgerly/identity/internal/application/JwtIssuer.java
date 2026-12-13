package dev.ledgerly.identity.internal.application;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import dev.ledgerly.identity.Caller.Acting;
import dev.ledgerly.identity.MemberRole;
import dev.ledgerly.identity.Role;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/**
 * Issues the access tokens of the API: HS256 JWTs whose subject is the user id and whose {@code role} claim is the
 * user's role. A token that acts for a merchant also has the merchant's id ({@code mid}) and the user's role in it
 * ({@code mrole}). A token cannot be revoked, so its lifetime bounds the damage of a leaked one: a member removed from
 * a merchant keeps acting for it until their token expires.
 */
@Component
public class JwtIssuer {

    /** Name of the claim that holds the {@link Role}. */
    public static final String ROLE_CLAIM = "role";

    /** Name of the claim that holds the id of the merchant a token acts for. */
    public static final String MERCHANT_CLAIM = "mid";

    /** Name of the claim that holds the {@link MemberRole} of the user in that merchant. */
    public static final String MEMBER_ROLE_CLAIM = "mrole";

    private final JwtEncoder encoder;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    JwtIssuer(
            @Value("${ledgerly.security.jwt.secret}") String secret,
            @Value("${ledgerly.security.jwt.ttl:1h}") Duration ttl) {
        this(JwtKeys.secretKey(secret), ttl, Clock.systemUTC());
    }

    JwtIssuer(SecretKey key, Duration ttl, Clock clock) {
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(key));
        this.ttl = ttl;
        this.clock = clock;
    }

    public String issue(UUID userId, Role role) {
        return issue(userId, role, null);
    }

    public String issue(UUID userId, Role role, @Nullable Acting acting) {
        Instant now = clock.instant();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .subject(userId.toString())
                .claim(ROLE_CLAIM, role.name())
                .issuedAt(now)
                .expiresAt(now.plus(ttl));
        if (acting != null) {
            claims.claim(MERCHANT_CLAIM, acting.merchantId().toString())
                    .claim(MEMBER_ROLE_CLAIM, acting.role().name());
        }
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }

    /** How long a token stays valid after it is issued. */
    public Duration ttl() {
        return ttl;
    }
}
