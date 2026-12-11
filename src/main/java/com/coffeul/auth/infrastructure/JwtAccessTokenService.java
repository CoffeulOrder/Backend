package com.coffeul.auth.infrastructure;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.AuthenticatedAccess;
import com.coffeul.auth.api.StudentTerm;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * access 토큰 발급 · 검증 (rules.py AUTH_SPEC: JWT · HS256 · 유효 1시간).
 * 클레임: sub · typ(MEMBER|STAFF) · role · sch(고객만) · mer(OWNER·STAFF만) · iat · exp.
 */
@Component
public class JwtAccessTokenService {

    private static final String CLAIM_TYPE = "typ";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_SCHOOL = "sch";
    private static final String CLAIM_MERCHANT = "mer";
    private static final String CLAIM_APP_REVIEW = "review";
    private static final String CLAIM_SESSION_FAMILY = "sid";

    private final SecretKey key;
    private final Duration ttl;

    public JwtAccessTokenService(@Value("${coffeul.auth.jwt-secret}") String secret,
                                  @Value("${coffeul.auth.access-token-expire-minutes:60}") long ttlMinutes) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    public long ttlSeconds(AuthUser user, Instant now) {
        return Duration.between(now, expirationOf(user, now)).toSeconds();
    }

    public String encode(AuthUser user, Instant now) {
        return encode(user, now, null);
    }

    String encode(AuthUser user, Instant now, String sessionFamilyId) {
        var builder = Jwts.builder()
                .subject(String.valueOf(user.id()))
                .claim(CLAIM_TYPE, user.type().name())
                .claim(CLAIM_ROLE, user.role().name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expirationOf(user, now)));
        if (user.schoolId() != null) {
            builder.claim(CLAIM_SCHOOL, user.schoolId());
        }
        if (user.merchantId() != null) {
            builder.claim(CLAIM_MERCHANT, user.merchantId());
        }
        if (user.type() == AuthUser.SubjectType.MEMBER && user.appReview()) {
            builder.claim(CLAIM_APP_REVIEW, true);
        }
        if (sessionFamilyId != null) {
            builder.claim(CLAIM_SESSION_FAMILY, sessionFamilyId);
        }
        return builder.signWith(key).compact();
    }

    private Instant expirationOf(AuthUser user, Instant now) {
        Instant expiration = now.plus(ttl);
        if (user.type() == AuthUser.SubjectType.MEMBER && !user.appReview()) {
            Instant termEnd = StudentTerm.at(now).endsAt();
            if (termEnd.isBefore(expiration)) {
                return termEnd;
            }
        }
        return expiration;
    }

    /** Authorization 헤더의 access 토큰을 검증하고 AuthUser로 되돌린다. 무효 · 만료면 C002(401). */
    public AuthUser decode(String token) {
        return userFrom(verifiedClaims(token));
    }

    /** 장시간 연결을 위해 검증된 토큰에 기록된 만료 시각까지 제공한다. */
    public AuthenticatedAccess decodeAuthenticatedAccess(String token) {
        Claims claims = verifiedClaims(token);
        Date expiration = claims.getExpiration();
        if (expiration == null) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        return new AuthenticatedAccess(userFrom(claims), expiration.toInstant(),
                claims.get(CLAIM_SESSION_FAMILY, String.class));
    }

    private Claims verifiedClaims(String token) {
        try {
            return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
    }

    private AuthUser userFrom(Claims claims) {
        try {
            Long id = Long.valueOf(claims.getSubject());
            AuthUser.SubjectType type = AuthUser.SubjectType.valueOf(claims.get(CLAIM_TYPE, String.class));
            Date issuedAt = claims.getIssuedAt();
            boolean review = type == AuthUser.SubjectType.MEMBER
                    && Boolean.TRUE.equals(claims.get(CLAIM_APP_REVIEW, Boolean.class));
            if (type == AuthUser.SubjectType.MEMBER && !review
                    && (issuedAt == null || !StudentTerm.at(Instant.now()).contains(issuedAt.toInstant()))) {
                throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
            }
            AuthUser.Role role = AuthUser.Role.valueOf(claims.get(CLAIM_ROLE, String.class));
            Long schoolId = claims.get(CLAIM_SCHOOL, Long.class);
            Long merchantId = claims.get(CLAIM_MERCHANT, Long.class);
            return new AuthUser(id, type, role, schoolId, merchantId, review);
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
    }
}
