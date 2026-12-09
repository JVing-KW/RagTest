package com.example.ragtest.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.example.ragtest.service.DocumentIngestionService;
import com.example.ragtest.service.RagService;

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

    /** 질문: {"question": "..."} */
    @PostMapping("/chat")
    public RagService.Answer chat(@RequestBody ChatRequest request) {
        return ragService.ask(request.question());
    }

    public record DocumentRequest(String source, String content) {
    }

    public record ChatRequest(String question) {
    }
}
