package com.example.ragtest.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 관리자 전용 API(질문 기록 조회, 문서 삭제·교체, 큰 문서 등록) 보호.
 * X-Admin-Token 헤더가 ADMIN_TOKEN 과 같아야 한다. ADMIN_TOKEN 이 비어 있으면 관리자 API 는 꺼진다(404).
 */
@Component
public class AdminAuth {

    public static final String HEADER = "X-Admin-Token";

    private final String adminToken;

    public AdminAuth(@Value("${app.admin.token:}") String adminToken) {
        this.adminToken = adminToken;
    }

    public void check(String token) {
        if (adminToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        boolean ok = token != null && MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8), adminToken.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }
}
