package com.coffeul.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * 브라우저에서 도는 관리자 웹이 API를 부를 수 있게 출처(origin)를 허용한다.
 * {@code coffeul.web.admin-allowed-origins}가 비어 있으면 아무 출처도 열지 않는다. 앱(네이티브)은 CORS와 무관하다.
 * 토큰은 Authorization 헤더로만 주고받으므로 쿠키(allowCredentials)는 켜지 않는다.
 */
@Configuration
public class AdminWebCorsConfig implements WebMvcConfigurer {

    private final List<String> allowedOrigins;

    public AdminWebCorsConfig(@Value("${coffeul.web.admin-allowed-origins:}") List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins.stream().filter(origin -> !origin.isBlank()).toList();
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.isEmpty()) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
    }
}
