package com.coffeul.auth.infrastructure.security;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.AuthenticatedAccess;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.util.Optional;

/**
 * Authorization 헤더의 access 토큰에서 컨트롤러 인자 {@link AuthUser}를 만든다.
 * 연결을 유지하는 API에는 {@link AuthenticatedAccess}로 검증된 만료 시각까지 제공한다.
 *
 * <p>헤더 파싱과 토큰 검증은 auth에 두고, 컨트롤러는 필요한 인증 인자 타입을 선언한다.
 *
 * <p>헤더가 없거나 Bearer 형식이 아니거나 토큰이 무효 · 만료면 C002(401). 계정 상태(탈퇴 · 정지) 확인은
 * 여기서 하지 않는다 — REQ-AUTH-012는 주문 생성 · 결제 승인 · 매장용 API가 각자 DB에서 확인하도록 정했고,
 * auth가 그걸 하려면 다른 모듈을 import해야 해서 모듈 경계(REQ-AUTH-011)가 깨진다.
 *
 * <p>MS-27과 함께 들어올 JwtFilter · SecurityConfig가 앞단에서 토큰을 먼저 검증하게 되어도 이 리졸버는
 * 그대로 쓸 수 있다. 그때는 여기서 다시 파싱하지 말고 필터가 넣어둔 값을 꺼내도록 바꾸면 된다.
 */
@Component
public class AuthUserArgumentResolver implements HandlerMethodArgumentResolver {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtAccessTokenService jwtAccessTokenService;

    public AuthUserArgumentResolver(JwtAccessTokenService jwtAccessTokenService) {
        this.jwtAccessTokenService = jwtAccessTokenService;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        Class<?> type = parameter.getParameterType();
        return AuthUser.class.equals(parameter.nestedIfOptional().getNestedParameterType())
                || AuthenticatedAccess.class.equals(type);
    }

    @Override
    public Object resolveArgument(MethodParameter parameter,
                                  ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest,
                                  WebDataBinderFactory binderFactory) {
        String authorization = webRequest.getHeader(HttpHeaders.AUTHORIZATION);
        if (Optional.class.equals(parameter.getParameterType())) {
            return authorization == null ? Optional.empty()
                    : Optional.of(jwtAccessTokenService.decode(bearerToken(authorization)));
        }
        String token = bearerToken(authorization);
        if (AuthenticatedAccess.class.equals(parameter.getParameterType())) {
            return jwtAccessTokenService.decodeAuthenticatedAccess(token);
        }
        return jwtAccessTokenService.decode(token);
    }

    /**
     * {@code Authorization: Bearer <token>}에서 토큰만 꺼낸다. 형식이 아니면 C002(401).
     * RFC 6750은 스킴 이름을 대소문자 구분 없이 보라고 해서 {@code bearer}도 받는다.
     */
    static String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null
                || !authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        String token = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        return token;
    }
}
