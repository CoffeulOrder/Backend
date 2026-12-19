package com.coffeul.auth.infrastructure;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StudentTerm;
import com.coffeul.auth.api.TokenIssuer;
import com.coffeul.auth.domain.RefreshToken;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Component
public class DefaultTokenIssuer implements TokenIssuer {

    private final JwtAccessTokenService jwtAccessTokenService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final long staffRefreshDays;

    public DefaultTokenIssuer(JwtAccessTokenService jwtAccessTokenService,
                               RefreshTokenRepository refreshTokenRepository,
                               @Value("${coffeul.auth.staff-refresh-token-expire-days:30}") long staffRefreshDays) {
        this.jwtAccessTokenService = jwtAccessTokenService;
        this.refreshTokenRepository = refreshTokenRepository;
        this.staffRefreshDays = staffRefreshDays;
    }

    @Override
    @Transactional
    public TokenPair issue(AuthUser user) {
        return issueInternal(user, UUID.randomUUID().toString(), Instant.now());
    }

    @Override
    @Transactional
    public TokenPair issue(AuthUser user, Instant issuedAt) {
        return issueInternal(user, UUID.randomUUID().toString(), issuedAt);
    }

    @Override
    @Transactional
    public TokenPair rotate(AuthUser user, String familyId, Instant issuedAt) {
        return issueInternal(user, familyId, issuedAt);
    }

    private TokenPair issueInternal(AuthUser user, String familyId, Instant now) {
        String accessToken = jwtAccessTokenService.encode(user, now,
                user.type() == AuthUser.SubjectType.MEMBER ? familyId : null);
        String refreshTokenPlain = RefreshTokenGenerator.generate();
        Instant refreshExpiry = user.type() == AuthUser.SubjectType.MEMBER && !user.appReview()
                ? StudentTerm.at(now).endsAt() : now.plus(staffRefreshDays, ChronoUnit.DAYS);

        RefreshToken token = RefreshToken.issue(user.type().name(), user.id(),
                TokenHasher.sha256Hex(refreshTokenPlain), familyId, now, refreshExpiry);
        refreshTokenRepository.save(token);

        return new TokenPair(accessToken, refreshTokenPlain, jwtAccessTokenService.ttlSeconds(user, now));
    }
}
