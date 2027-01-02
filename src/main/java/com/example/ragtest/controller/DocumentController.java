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
import com.example.ragtest.service.IngestQueueService;
import com.example.ragtest.service.DocumentQueryService;

import lombok.RequiredArgsConstructor;

/** 문서(지식) 등록·조회·삭제. 등록·재시도·삭제는 관리자 토큰이 필요하다 (등록한 문서는 모든 사용자의 답변 근거가 된다). */
@RestController
@RequestMapping("/api/documents")
@RequiredArgsConstructor
public class DocumentController {

    private final DocumentIngestionService ingestionService;
    private final DocumentQueryService queryService;
    private final AdminAuth adminAuth;
    private final IngestQueueService queueService;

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
     * JSON으로 텍스트 문서 추가 (X-Admin-Token 필요): {"source": "메모", "content": "...", "type": "law"(선택)}.
     * 같은 이름이 이미 있으면 내용이 바뀐 경우에만 새 버전으로 교체한다 (응답의 status 참고).
     * type=law 면 조문·항 단위로 자르고, 개정본은 바뀐 조·항만 고친다 (응답의 law 참고).
     */
    @PostMapping
    public DocumentIngestionService.IngestResult addDocument(@RequestBody DocumentRequest request,
                                                             @RequestHeader(value = AdminAuth.HEADER, required = false) String token) {
        adminAuth.check(token);
        if (request.content() == null || request.content().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "content 가 비어 있습니다");
        }
        return ingest(request.content(), request.source(), request.type());
    }

    /** .txt / .md 파일 업로드 (X-Admin-Token 필요). 같은 이름이면 내용이 바뀐 경우에만 새 버전으로 교체한다. type=law 면 법령(조문·항 단위) */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DocumentIngestionService.IngestResult upload(@RequestParam("file") MultipartFile file,
                                                        @RequestParam(value = "type", required = false) String type,
                                                        @RequestHeader(value = AdminAuth.HEADER, required = false) String token)
            throws IOException {
        adminAuth.check(token);
        String source = file.getOriginalFilename();
        String content = new String(file.getBytes(), StandardCharsets.UTF_8);
        if (content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "빈 파일입니다");
        }
        return ingest(content, source, type);
    }

    /**
     * 청크가 적으면 바로 임베딩·저장하고(Colab 필요), 많으면(기본 9개 이상 ≈ A4 3장) 원본을 저장하면서
     * 배치 대기열에 넣고 status=QUEUED, jobId 로 응답한다. 처리는 배치 서버(ragbatch)가 정해진 시간에 한다.
     */
    private DocumentIngestionService.IngestResult ingest(String content, String source, String type) {
        return ingestionService.ingest(content, source, type);
    }

    /** 최근 배치 대기열 (최신 순) */
    @GetMapping("/jobs")
    public List<IngestQueueService.JobView> jobs(@RequestParam(defaultValue = "10") int limit) {
        return queueService.recent(Math.clamp(limit, 1, 50));
    }

    @GetMapping("/jobs/{jobId}")
    public IngestQueueService.JobView job(@PathVariable long jobId) {
        return queueService.get(jobId);
    }

    /** 실패한 작업을 다시 대기열에 넣는다 (X-Admin-Token 필요). 다음 배치 때 커밋한 청크 다음부터 이어서 처리된다 */
    @PostMapping("/jobs/{jobId}/restart")
    public IngestQueueService.JobView restart(@PathVariable long jobId,
                                              @RequestHeader(value = AdminAuth.HEADER, required = false) String token) {
        adminAuth.check(token);
        return queueService.retry(jobId);
    }


    public record DocumentRequest(String source, String content, String type) {
    }
}
