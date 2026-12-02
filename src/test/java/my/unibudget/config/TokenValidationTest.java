package my.unibudget.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import my.unibudget.auth.AppUser;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * The same validation rules as production (signature, issuer, audience, expiry, subject), exercised with a
 * locally generated ES256 key pair standing in for Supabase's. No real accounts or passwords involved.
 */
class TokenValidationTest {

    static final String ISSUER = "https://example-project.supabase.co/auth/v1";

    final ECKey supabaseKey = generate();
    final ECKey attackerKey = generate();
    final NimbusJwtDecoder decoder = decoderTrusting(supabaseKey);

    static ECKey generate() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static NimbusJwtDecoder decoderTrusting(ECKey key) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256,
                new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()))));
        processor.setJWTClaimsSetVerifier((claims, ctx) -> { });  // claims are checked by Spring's validators
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(SecurityConfig.validator(ISSUER));
        return decoder;
    }

    static String token(ECKey signer, String issuer, String audience, String subject, Instant expires) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer(issuer).audience(audience).subject(subject)
                    .claim("email", "student@test.invalid").claim("role", "authenticated")
                    .issueTime(Date.from(Instant.now().minusSeconds(60)))
                    .expirationTime(Date.from(expires))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(signer.getKeyID()).build(), claims);
            jwt.sign(new ECDSASigner(signer));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    final String userId = UUID.randomUUID().toString();
    final Instant later = Instant.now().plusSeconds(900);

    @Test
    void validSupabaseTokenIsAcceptedAndMapsToUser() {
        Jwt jwt = decoder.decode(token(supabaseKey, ISSUER, "authenticated", userId, later));
        AppUser user = (AppUser) SecurityConfig.toAppUser().convert(jwt).getPrincipal();
        assertThat(user.id()).hasToString(userId);
        assertThat(user.email()).isEqualTo("student@test.invalid");
    }

    @Test
    void tokenSignedByAnotherKeyIsRejected() {
        assertThatThrownBy(() -> decoder.decode(token(attackerKey, ISSUER, "authenticated", userId, later)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void wrongIssuerIsRejected() {
        assertThatThrownBy(() -> decoder.decode(token(supabaseKey, "https://evil.example/auth/v1", "authenticated", userId, later)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void wrongAudienceIsRejected() {
        assertThatThrownBy(() -> decoder.decode(token(supabaseKey, ISSUER, "anon", userId, later)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void expiredTokenIsRejected() {
        assertThatThrownBy(() -> decoder.decode(token(supabaseKey, ISSUER, "authenticated", userId,
                Instant.now().minusSeconds(3600)))).isInstanceOf(JwtException.class);
    }

    @Test
    void nonUuidSubjectIsRejected() {
        assertThatThrownBy(() -> decoder.decode(token(supabaseKey, ISSUER, "authenticated", "admin", later)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void tamperedPayloadIsRejected() {
        String good = token(supabaseKey, ISSUER, "authenticated", userId, later);
        String[] parts = good.split("\\.");
        String otherUser = token(supabaseKey, ISSUER, "authenticated", UUID.randomUUID().toString(), later).split("\\.")[1];
        assertThatThrownBy(() -> decoder.decode(parts[0] + "." + otherUser + "." + parts[2]))
                .isInstanceOf(JwtException.class);
    }
}
