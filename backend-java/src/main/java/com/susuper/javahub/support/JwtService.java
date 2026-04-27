package com.susuper.javahub.support;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.susuper.javahub.config.AppProperties;
import java.time.Instant;
import java.util.Date;
import org.springframework.stereotype.Component;

@Component
public class JwtService {

    private final Algorithm algorithm;

    public JwtService(AppProperties properties) {
        this.algorithm = Algorithm.HMAC256(properties.getJwtSecret());
    }

    public String createToken(long userId, String username, String role, Long cityId) {
        Instant now = Instant.now();
        com.auth0.jwt.JWTCreator.Builder builder = JWT.create()
            .withIssuedAt(Date.from(now))
            .withExpiresAt(Date.from(now.plusSeconds(24 * 3600L)))
            .withClaim("userId", userId)
            .withClaim("username", username)
            .withClaim("role", role);
        if (cityId != null) {
            builder.withClaim("cityId", cityId);
        }
        return builder.sign(algorithm);
    }

    public AuthUser parse(String token) {
        DecodedJWT jwt = JWT.require(algorithm).build().verify(token);
        Long cityId = jwt.getClaim("cityId").isNull() ? null : jwt.getClaim("cityId").asLong();
        return new AuthUser(
            jwt.getClaim("userId").asLong(),
            jwt.getClaim("username").asString(),
            jwt.getClaim("role").asString(),
            cityId
        );
    }
}
