package com.example.ragtest.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.chat.ChatLog;
import com.example.ragtest.chat.ChatLogRepository;

/**
 * 저장된 질문 기록 조회 (관리자용).
 * 서버가 외부에 공개되어 있으므로 ADMIN_TOKEN 이 설정돼 있고 X-Admin-Token 헤더가 일치할 때만 응답한다.
 * ADMIN_TOKEN 이 비어 있으면 이 API 는 꺼진다(404).
 */
@RestController
@RequestMapping("/api/chats")
public class ChatLogController {

    private final ChatLogRepository repository;
    private final String adminToken;

    public ChatLogController(ChatLogRepository repository, @Value("${app.admin.token:}") String adminToken) {
        this.repository = repository;
        this.adminToken = adminToken;
    }

    /** 최신 질문부터. 예: curl -H "X-Admin-Token: ..." "http://서버/api/chats?page=0&size=20" */
    @GetMapping
    public Map<String, Object> list(@RequestHeader(value = "X-Admin-Token", required = false) String token,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        checkToken(token);
        Page<ChatLog> result = repository.findAllByOrderByCreatedAtDesc(
                PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100)));
        return Map.of(
                "total", result.getTotalElements(),
                "page", result.getNumber(),
                "items", result.getContent().stream().map(ChatLogView::from).toList());
    }

    private void checkToken(String token) {
        if (adminToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        boolean ok = token != null && MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8), adminToken.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    public record ChatLogView(Long id, Instant createdAt, String question, String answer, List<String> sources,
                              long elapsedMs, String clientIp, String error) {

        static ChatLogView from(ChatLog c) {
            return new ChatLogView(c.getId(), c.getCreatedAt(), c.getQuestion(), c.getAnswer(), c.getSources(),
                    c.getElapsedMs(), c.getClientIp(), c.getError());
        }
    }
}
