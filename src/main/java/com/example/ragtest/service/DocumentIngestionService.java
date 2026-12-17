package com.example.ragtest.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.document.DocumentRaw;
import com.example.ragtest.document.DocumentRawRepository;

/**
 * 문서 등록: 원본을 먼저 저장(적재)하고, 최신 원본으로 청크를 만든다(변환).
 *
 * <pre>
 * 1. 이름과 내용을 정규화하고 내용의 SHA-256 해시를 계산한다
 * 2. 같은 문서의 최신 원본과 해시가 같고 청크도 있으면 → 아무것도 하지 않는다 (UNCHANGED)
 *    (청크를 먼저 만들어 보고, 하나도 안 나오면 아무것도 바꾸지 않고 400 으로 거절한다)
 * 3. 해시가 다르면 → 새 버전으로 원본을 저장하고 이전 버전은 최신 아님으로 표시한다
 * 4. 같은 이름의 기존 청크를 모두 지우고, 최신 원본으로 청크를 다시 만들어 넣는다
 * </pre>
 *
 * 3~4 는 한 트랜잭션이다. 임베딩(Ollama)이 실패하면 원본 저장과 기존 청크 삭제도 함께 취소되어
 * 예전 상태가 그대로 남는다 (PgVectorStore 는 같은 DataSource 의 JdbcTemplate 을 쓰므로 트랜잭션에 함께 묶인다).
 */
@Service
public class DocumentIngestionService {

    private final VectorStore vectorStore;
    private final DocumentRawRepository rawRepository;
    private final DocumentQueryService queryService;
    private final TokenTextSplitter splitter = TokenTextSplitter.builder()
            .withChunkSize(500)
            .withChunkOverlap(50)
            .build();

    public DocumentIngestionService(VectorStore vectorStore, DocumentRawRepository rawRepository,
                                    DocumentQueryService queryService) {
        this.vectorStore = vectorStore;
        this.rawRepository = rawRepository;
        this.queryService = queryService;
    }

    @Transactional
    public IngestResult ingest(String content, String source) {
        String name = normalizeName(source);
        String text = normalizeContent(content);
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "내용이 비어 있습니다");
        }
        String hash = sha256(text);

        Optional<DocumentRaw> latest = rawRepository.findFirstByDocKeyOrderByVersionDesc(name);
        boolean sameContent = latest.isPresent() && latest.get().getContentHash().equals(hash);
        if (sameContent) {
            int existing = queryService.countBySource(name);
            if (existing > 0) {
                return new IngestResult(name, latest.get().getVersion(), existing, 0, Status.UNCHANGED);
            }
        }

        // 원본은 그대로인데 청크만 지워진 경우(관리 화면에서 삭제 등)는 버전을 그대로 두고 청크만 다시 만든다
        int version = sameContent ? latest.get().getVersion() : latest.map(r -> r.getVersion() + 1).orElse(1);

        // DB 를 바꾸기 전에 청크부터 만든다. 너무 짧아 청크가 하나도 안 나오면 조용히 넘어가지 말고 거절한다
        Map<String, Object> metadata = Map.of(
                "source", name,
                "uploaded_at", Instant.now().toString(),
                "version", version,
                "content_hash", hash);
        List<Document> chunks = splitter.apply(List.of(new Document(text, metadata)));
        if (chunks.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "내용이 너무 짧아 등록할 청크가 없습니다");
        }

        Status status;
        if (sameContent) {
            status = Status.RESTORED;
        } else {
            latest.ifPresent(DocumentRaw::markOutdated);
            rawRepository.save(DocumentRaw.of(name, version, text, hash));
            status = latest.isPresent() ? Status.UPDATED : Status.CREATED;
        }

        // 원본 테이블이 생기기 전에 올린 문서도 같은 이름이면 여기서 교체된다
        int replaced = queryService.deleteBySource(name);
        if (status == Status.CREATED && replaced > 0) {
            status = Status.UPDATED;
        }
        vectorStore.add(chunks);
        return new IngestResult(name, version, chunks.size(), replaced, status);
    }

    /** 문서 이름은 NFC 로 (Mac 파일명은 한글이 자모로 분리된 NFD 라서 검색·비교가 어긋남) */
    static String normalizeName(String source) {
        String name = source == null || source.isBlank() ? "이름 없음" : source.strip();
        return Normalizer.normalize(name, Normalizer.Form.NFC);
    }

    /**
     * 내용이 실제로 같으면 해시도 같도록 정규화한다:
     * BOM 제거, 줄바꿈 통일(\r\n, \r → \n), 줄 끝 공백 제거, 한글 NFC, 앞뒤 공백 제거.
     */
    static String normalizeContent(String content) {
        if (content == null) {
            return "";
        }
        String text = content.replace("﻿", "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("(?m)[ \\t]+$", "");
        return Normalizer.normalize(text, Normalizer.Form.NFC).strip();
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public enum Status {
        /** 처음 등록 */
        CREATED,
        /** 내용이 바뀌어 새 버전으로 교체 */
        UPDATED,
        /** 최신 원본과 내용이 같아 아무것도 하지 않음 */
        UNCHANGED,
        /** 원본은 같고 지워진 청크만 다시 만듦 */
        RESTORED
    }

    /**
     * @param source         정규화한 문서 이름
     * @param version        원본 버전
     * @param chunks         지금 벡터 테이블에 있는 이 문서의 청크 수
     * @param replacedChunks 이번에 지우고 교체한 이전 청크 수
     */
    public record IngestResult(String source, int version, int chunks, int replacedChunks, Status status) {
    }
}
