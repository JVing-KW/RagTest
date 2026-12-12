package com.example.ragtest.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 프론트엔드를 다른 주소에서 띄웠을 때 /api 호출을 허용한다.
 * Vite 개발 서버 프록시도 브라우저의 Origin 헤더를 그대로 넘기기 때문에 개발 중에도 이 설정이 적용된다.
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final String[] allowedOriginPatterns;

    public CorsConfig(@Value("${app.cors.allowed-origins}") String[] allowedOriginPatterns) {
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                // 패턴 방식: 정확한 주소(https://rag.example.com)와 포트 와일드카드(http://localhost:[*]) 둘 다 쓸 수 있다.
                .allowedOriginPatterns(allowedOriginPatterns)
                .allowedMethods("GET", "POST", "DELETE", "OPTIONS");
    }
}
