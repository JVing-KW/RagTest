package com.example.ragtest.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.config.AdminAuth;
import com.example.ragtest.llm.OllamaHealth;
import com.example.ragtest.service.DocumentIngestionService;
import com.example.ragtest.service.DocumentQueryService;

import lombok.RequiredArgsConstructor;

/** 문서(지식) 등록·조회·삭제. 삭제는 관리자 토큰이 필요하다. */
@RestController
@RequestMapping("/api/documents")
@RequiredArgsConstructor
public class DocumentController {

    private final DocumentIngestionService ingestionService;
    private final DocumentQueryService queryService;
    private final AdminAuth adminAuth;
    private final OllamaHealth ollamaHealth;

    /** 등록된 문서 목록 (최근 등록 순) */
    @GetMapping
    public List<DocumentQueryService.DocumentSummary> list() {
        return queryService.list();
    }

    /** 문서의 청크 내용 */
    @GetMapping("/{id}")
    public List<DocumentQueryService.Chunk> chunks(@PathVariable String id) {
        List<DocumentQueryService.Chunk> chunks = queryService.chunks(id);
        if (chunks.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return chunks;
    }

    /** 문서 삭제 (X-Admin-Token 필요) */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id,
                                      @RequestHeader(value = AdminAuth.HEADER, required = false) String token) {
        adminAuth.check(token);
        int deleted = queryService.delete(id);
        if (deleted == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return Map.of("id", id, "deletedChunks", deleted);
    }

    /**
     * JSON으로 텍스트 문서 추가: {"source": "메모", "content": "..."}.
     * 같은 이름이 이미 있으면 내용이 바뀐 경우에만 새 버전으로 교체한다 (응답의 status 참고).
     */
    @PostMapping
    public DocumentIngestionService.IngestResult addDocument(@RequestBody DocumentRequest request) {
        if (request.content() == null || request.content().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "content 가 비어 있습니다");
        }
        requireEmbedding();
        return ingestionService.ingest(request.content(), request.source());
    }

    /** .txt / .md 파일 업로드. 같은 이름이면 내용이 바뀐 경우에만 새 버전으로 교체한다 */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DocumentIngestionService.IngestResult upload(@RequestParam("file") MultipartFile file) throws IOException {
        String source = file.getOriginalFilename();
        String content = new String(file.getBytes(), StandardCharsets.UTF_8);
        if (content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "빈 파일입니다");
        }
        requireEmbedding();
        return ingestionService.ingest(content, source);
    }

    /** 문서 등록은 임베딩(Colab 의 bge-m3)이 필요하다. 꺼져 있으면 500 대신 이유를 알려 준다 */
    private void requireEmbedding() {
        if (!ollamaHealth.isUp()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "임베딩 서버(Colab)가 꺼져 있어 지금은 문서를 등록할 수 없습니다");
        }
    }

    public record DocumentRequest(String source, String content) {
    }
}
