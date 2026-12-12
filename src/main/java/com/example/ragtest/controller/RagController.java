package com.example.ragtest.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.service.DocumentIngestionService;
import com.example.ragtest.service.RagService;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RagController {

    private final DocumentIngestionService ingestionService;
    private final RagService ragService;

    /** JSON으로 텍스트 문서 추가: {"source": "메모", "content": "..."} */
    @PostMapping("/documents")
    public Map<String, Object> addDocument(@RequestBody DocumentRequest request) {
        int chunks = ingestionService.ingest(request.content(), request.source());
        return Map.of("source", request.source(), "chunks", chunks);
    }

    /** .txt / .md 파일 업로드 */
    @PostMapping(value = "/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) throws IOException {
        String source = file.getOriginalFilename();
        int chunks = ingestionService.ingest(new String(file.getBytes(), StandardCharsets.UTF_8), source);
        return Map.of("source", source, "chunks", chunks);
    }

    /** 질문: {"question": "..."}. 질문과 답변은 chat_log 에 저장된다. */
    @PostMapping("/chat")
    public RagService.Answer chat(@RequestBody ChatRequest request, HttpServletRequest http) {
        if (request.question() == null || request.question().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question 이 비어 있습니다");
        }
        return ragService.ask(request.question().strip(), clientIp(http));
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

    public record DocumentRequest(String source, String content) {
    }

    public record ChatRequest(String question) {
    }
}
