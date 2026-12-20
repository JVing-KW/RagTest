package com.example.ragtest.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.agent.AgentService;
import com.example.ragtest.llm.OllamaHealth;
import com.example.ragtest.service.ChatCommand;
import com.example.ragtest.service.RagService;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Flux;

/** 질문 API. 질문과 답변은 chat_log 에 저장된다. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RagController {

    private final RagService ragService;
    private final AgentService agentService;
    private final OllamaHealth ollamaHealth;

    /** 한 번에 응답: {"question": "...", "model": "선택", "messages": [{"role","content"}, ...]} */
    @PostMapping("/chat")
    public RagService.Answer chat(@RequestBody ChatRequest request, HttpServletRequest http) {
        return ragService.ask(toCommand(request, http));
    }

    /** 스트리밍 응답 (SSE). 이벤트: meta, sources, thinking, delta, done, error */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> chatStream(@RequestBody ChatRequest request, HttpServletRequest http) {
        return ragService.stream(toCommand(request, http));
    }

    /**
     * 에이전트 모드: 모델이 도구(문서 검색, 문서 목록, 현재 시각)를 골라 쓰며 답한다.
     * 스트리밍 없이 한 번에 응답하고, 도구를 쓴 단계(steps)를 함께 돌려준다.
     */
    @PostMapping("/agent")
    public AgentService.AgentAnswer agent(@RequestBody ChatRequest request, HttpServletRequest http) {
        ChatCommand cmd = toCommand(request, http);
        if (!ollamaHealth.isUp()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "답변 서버(Colab)가 꺼져 있어 에이전트를 쓸 수 없습니다");
        }
        return agentService.run(cmd);
    }

    private static ChatCommand toCommand(ChatRequest request, HttpServletRequest http) {
        if (request.question() == null || request.question().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question 이 비어 있습니다");
        }
        return new ChatCommand(request.question().strip(), request.model(), request.messages(), clientIp(http));
    }

    /**
     * nginx 를 거치면 실제 사용자 IP 는 X-Real-IP 헤더에 있다 (nginx-ragtest.conf 에서 설정).
     * 로컬 개발처럼 프록시가 없으면 연결된 주소를 쓴다.
     */
    private static String clientIp(HttpServletRequest http) {
        String realIp = http.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp;
        }
        String forwarded = http.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].strip();
        }
        return http.getRemoteAddr();
    }

    /** messages: 이번 질문 이전의 대화 (오래된 것부터) */
    public record ChatRequest(String question, String model, List<ChatCommand.Turn> messages) {
    }
}
