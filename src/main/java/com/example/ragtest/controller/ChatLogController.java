package com.example.ragtest.controller;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.ragtest.chat.ChatLog;
import com.example.ragtest.chat.ChatLogRepository;
import com.example.ragtest.config.AdminAuth;

import lombok.RequiredArgsConstructor;

/** 저장된 질문 기록 조회 (관리자용, X-Admin-Token 필요). */
@RestController
@RequestMapping("/api/chats")
@RequiredArgsConstructor
public class ChatLogController {

    private final ChatLogRepository repository;
    private final AdminAuth adminAuth;

    /** 최신 질문부터. 예: curl -H "X-Admin-Token: ..." "http://서버/api/chats?page=0&size=20" */
    @GetMapping
    public Map<String, Object> list(@RequestHeader(value = AdminAuth.HEADER, required = false) String token,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        adminAuth.check(token);
        Page<ChatLog> result = repository.findAllByOrderByCreatedAtDesc(
                PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100)));
        return Map.of(
                "total", result.getTotalElements(),
                "page", result.getNumber(),
                "items", result.getContent().stream().map(ChatLogView::from).toList());
    }

    public record ChatLogView(Long id, Instant createdAt, String model, String question, String answer,
                              List<String> sources, long elapsedMs, String clientIp, String error) {

        static ChatLogView from(ChatLog c) {
            return new ChatLogView(c.getId(), c.getCreatedAt(), c.getModel(), c.getQuestion(), c.getAnswer(),
                    c.getSources(), c.getElapsedMs(), c.getClientIp(), c.getError());
        }
    }
}
