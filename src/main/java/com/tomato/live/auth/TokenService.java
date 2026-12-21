package com.tomato.live.auth;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class TokenService implements JwtDecoder {
    private static final String ISSUER = "tomato-live";
    private final JwtEncoder encoder;
    private final NimbusJwtDecoder decoder;
    private final UserRepository users;

    public TokenService(@Value("${tomato.jwt-secret}") String secret, UserRepository users) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isBlank() || bytes.length < 32) {
            throw new IllegalArgumentException("JWT_SECRET requires at least 32 random bytes");
        }
        this.users = users;
        var key = new SecretKeySpec(bytes, "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
    }

    public String issue(User user) {
        Instant now = Instant.now();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        var claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(user.getId().toString())
                .claim("role", user.getRole().name())
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofHours(1)))
                .build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    @Override
    public Jwt decode(String token) {
        Jwt jwt = decoder.decode(token);
        if (jwt.getExpiresAt() == null || jwt.getSubject() == null) {
            throw new BadJwtException("Missing required claims");
        }
        UUID id;
        try {
            id = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException ex) {
            throw new BadJwtException("Invalid subject");
        }
        users.findById(id)
                .filter(User::isActive)
                .filter(user -> user.getRole().name().equals(jwt.getClaimAsString("role")))
                .orElseThrow(() -> new BadJwtException("Account unavailable"));
        return jwt;
    }
}
