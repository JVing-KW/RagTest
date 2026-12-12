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

    /** JSON으로 텍스트 문서 추가: {"source": "메모", "content": "..."} */
    @PostMapping
    public Map<String, Object> addDocument(@RequestBody DocumentRequest request) {
        if (request.content() == null || request.content().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "content 가 비어 있습니다");
        }
        int chunks = ingestionService.ingest(request.content(), request.source());
        return Map.of("source", request.source() == null ? "" : request.source(), "chunks", chunks);
    }

    /** .txt / .md 파일 업로드 */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) throws IOException {
        String source = file.getOriginalFilename();
        String content = new String(file.getBytes(), StandardCharsets.UTF_8);
        if (content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "빈 파일입니다");
        }
        int chunks = ingestionService.ingest(content, source);
        return Map.of("source", source == null ? "" : source, "chunks", chunks);
    }

    public record DocumentRequest(String source, String content) {
    }
}
