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
import java.util.UUID;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.document.DocumentRaw;
import com.example.ragtest.document.DocumentRawRepository;
import com.example.ragtest.law.LawChunker;
import com.example.ragtest.llm.OllamaHealth;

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
 * <p>
 * 청크가 {@code ingest.batch.min-chunks} 개(기본 9개 ≈ A4 3장) 이상이면 4 를 바로 하지 않고 원본을 저장하면서
 * 대기열(ingest_request)에 넣고 {@code QUEUED} 로 돌려준다. 임베딩과 저장은 별도 배치 서버(ragbatch)가
 * 정해진 시간에 Spring Batch 로 나눠서 한다. 그래서 큰 문서는 Colab 이 꺼져 있어도 올릴 수 있다.
 * <p>
 * 청크 규칙(분할 크기, id, 메타데이터)을 바꾸면 ragbatch 의 같은 코드도 함께 바꿔야 한다.
 * <p>
 * 청크 id 는 (문서 이름, 버전, 순번)으로 정해진다. 같은 청크를 다시 넣으면 PgVectorStore 가 덮어쓰므로(upsert)
 * 배치를 재시작하거나 다시 올려도 중복되지 않는다.
 * <p>
 * <b>법령(type=law)</b>은 조문·항 단위로 자른다({@link LawChunker}). 청크 id 에 버전이 없어서 개정돼도
 * 같은 조·항은 같은 행이 수정된다. 청크 텍스트 해시를 비교해 바뀐 조·항만 임베딩하고, 그대로인 조·항은
 * 메타데이터(버전)만 고치고, 새 원본에 없는 조문은 지운다. 바뀐 조·항이 많으면 같은 기준으로 배치 대기열에 넣는다.
 */
@Service
public class DocumentIngestionService {

    private final VectorStore vectorStore;
    private final DocumentRawRepository rawRepository;
    private final DocumentQueryService queryService;
    private final IngestQueueService queue;
    private final OllamaHealth ollamaHealth;
    private final int batchMinChunks;
    private final int adminMinChunks;
    private static final TokenTextSplitter SPLITTER = TokenTextSplitter.builder()
            .withChunkSize(500)
            .withChunkOverlap(50)
            .build();

    public DocumentIngestionService(VectorStore vectorStore, DocumentRawRepository rawRepository,
                                    DocumentQueryService queryService, IngestQueueService queue,
                                    OllamaHealth ollamaHealth,
                                    @Value("${ingest.batch.min-chunks:9}") int batchMinChunks,
                                    @Value("${ingest.admin.min-chunks:9}") int adminMinChunks) {
        this.vectorStore = vectorStore;
        this.rawRepository = rawRepository;
        this.queryService = queryService;
        this.queue = queue;
        this.ollamaHealth = ollamaHealth;
        this.batchMinChunks = batchMinChunks;
        this.adminMinChunks = adminMinChunks;
    }

    @Transactional
    public IngestResult ingest(String content, String source) {
        return ingest(content, source, null);
    }

    /** 관리자 확인 없이 등록한다 (내부·테스트용). 외부 요청은 아래 메서드를 쓴다 */
    @Transactional
    public IngestResult ingest(String content, String source, String type) {
        return ingest(content, source, type, () -> { });
    }

    /**
     * @param type       null 또는 "text" = 일반 문서, "law" = 법령(조문·항 단위)
     * @param adminCheck 청크가 {@code ingest.admin.min-chunks} 개 이상이거나, 이미 있는 문서의 내용을
     *                   바꿀 때 부른다. 관리자가 아니면 예외를 던진다
     */
    @Transactional
    public IngestResult ingest(String content, String source, String type, Runnable adminCheck) {
        String docType = docType(type);
        String name = normalizeName(source);
        String text = normalizeContent(content);
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "내용이 비어 있습니다");
        }
        String hash = sha256(text);

        Optional<DocumentRaw> latest = rawRepository.findFirstByDocKeyOrderByVersionDesc(name);
        // 같은 내용이라도 자르는 방식이 바뀌면 새 버전으로 본다
        boolean sameContent = latest.isPresent() && latest.get().getContentHash().equals(hash)
                && java.util.Objects.equals(latest.get().getDocType(), docType);

        // 원본은 그대로인데 청크만 지워진 경우(관리 화면에서 삭제 등)는 버전을 그대로 두고 청크만 다시 만든다
        int version = sameContent ? latest.get().getVersion() : latest.map(r -> r.getVersion() + 1).orElse(1);
        // 이미 있는 문서를 남이 바꾸지 못하게 한다. 내용이 같으면 바뀌는 것이 없으므로 확인하지 않는다
        if (!sameContent && exists(name)) {
            adminCheck.run();
        }
        if (docType != null) {
            return ingestLaw(name, text, hash, version, sameContent, latest, adminCheck);
        }

        // DB 를 바꾸기 전에 청크부터 만든다. 너무 짧아 청크가 하나도 안 나오면 조용히 넘어가지 말고 거절한다
        List<Document> chunks = chunksOf(name, version, text, hash, Instant.now());
        if (chunks.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "내용이 너무 짧아 등록할 청크가 없습니다");
        }
        checkAdmin(chunks.size(), adminCheck);

        if (sameContent) {
            // 최신 버전 청크가 빠짐없이 있고 다른 버전 청크가 섞여 있지 않을 때만 그대로 둔다
            // (배치가 중간에 실패해 일부만 들어간 경우는 다시 만든다)
            int existing = queryService.countBySource(name);
            if (existing == chunks.size() && queryService.countBySourceAndVersion(name, version) == existing) {
                return new IngestResult(name, version, existing, 0, Status.UNCHANGED, null, null);
            }
        }

        // 바로 임베딩하는 작은 문서만 Colab 이 필요하다. DB 를 바꾸기 전에 확인한다
        boolean batch = chunks.size() >= batchMinChunks;
        if (!batch && !ollamaHealth.isUp()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "임베딩 서버(Colab)가 꺼져 있어 지금은 문서를 등록할 수 없습니다 (청크 " + batchMinChunks
                            + "개 이상인 큰 문서는 배치 대기열에 넣을 수 있습니다)");
        }
        queue.ensureNotRunning(name);

        Status status;
        if (sameContent) {
            status = Status.RESTORED;
        } else {
            latest.ifPresent(DocumentRaw::markOutdated);
            rawRepository.save(DocumentRaw.of(name, version, text, hash));
            status = latest.isPresent() ? Status.UPDATED : Status.CREATED;
        }

        // 큰 문서: 원본과 함께 대기열에 넣고 끝낸다. 배치 서버가 처리하기 전까지 이전 청크는 그대로 검색된다
        if (batch) {
            long jobId = queue.enqueue(name, version, chunks.size());
            return new IngestResult(name, version, chunks.size(), queryService.countBySource(name), Status.QUEUED, jobId, null);
        }

        // 대기 중인 큰 이전 버전이 나중에 처리되며 이 버전을 지우지 않도록 취소한다
        queue.cancelOpen(name);
        // 원본 테이블이 생기기 전에 올린 문서도 같은 이름이면 여기서 교체된다
        int replaced = queryService.deleteBySource(name);
        if (status == Status.CREATED && replaced > 0) {
            status = Status.UPDATED;
        }
        vectorStore.add(chunks);
        return new IngestResult(name, version, chunks.size(), replaced, status, null, null);
    }

    /** 법령: 조문·항 단위로 바뀐 것만 고친다 (위 일반 문서 흐름과 순서는 같다) */
    private IngestResult ingestLaw(String name, String text, String hash, int version, boolean sameContent,
                                   Optional<DocumentRaw> latest, Runnable adminCheck) {
        List<Document> chunks;
        try {
            chunks = LawChunker.chunksOf(name, version, text, hash, Instant.now());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "법령으로 자를 수 없습니다: " + e.getMessage());
        }
        checkAdmin(chunks.size(), adminCheck);
        Map<String, String> existing = queryService.chunkHashes(name);
        LawChunker.Diff diff = LawChunker.diff(chunks, existing);
        LawChanges changes = new LawChanges(diff.added(), diff.updated(), diff.unchanged().size(), diff.removed().size());

        if (sameContent && diff.isEmpty()) {
            return new IngestResult(name, version, chunks.size(), 0, Status.UNCHANGED, null, changes);
        }
        boolean batch = diff.toEmbed().size() >= batchMinChunks;
        if (!batch && !diff.toEmbed().isEmpty() && !ollamaHealth.isUp()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "임베딩 서버(Colab)가 꺼져 있어 지금은 바뀐 조문 " + diff.toEmbed().size() + "개를 임베딩할 수 없습니다 (바뀐 조문·항이 "
                            + batchMinChunks + "개 이상이면 배치 대기열에 넣을 수 있습니다)");
        }
        queue.ensureNotRunning(name);

        Status status;
        if (sameContent) {
            status = Status.RESTORED;
        } else {
            latest.ifPresent(DocumentRaw::markOutdated);
            rawRepository.save(DocumentRaw.of(name, version, text, hash, LawChunker.DOC_TYPE));
            status = latest.isPresent() || !existing.isEmpty() ? Status.UPDATED : Status.CREATED;
        }
        int replaced = diff.updated() + diff.removed().size();

        // 바뀐 조·항이 많으면 배치 서버가 같은 비교를 다시 해서 처리한다. 그 전까지 예전 조문이 검색된다
        if (batch) {
            long jobId = queue.enqueue(name, version, diff.toEmbed().size());
            return new IngestResult(name, version, chunks.size(), replaced, Status.QUEUED, jobId, changes);
        }
        queue.cancelOpen(name);
        if (!diff.toEmbed().isEmpty()) {
            vectorStore.add(diff.toEmbed());   // 같은 id 는 upsert 로 그 행이 수정된다
        }
        queryService.updateMetadata(diff.unchanged());
        queryService.deleteByIds(diff.removed());
        return new IngestResult(name, version, chunks.size(), replaced, status, null, changes);
    }

    /** 지금 검색되거나 배치를 기다리는 문서인가. 삭제한 문서는 원본 기록이 남아 있어도 없는 것으로 본다 */
    private boolean exists(String name) {
        return queryService.countBySource(name) > 0 || queue.hasOpen(name);
    }

    /** DB 를 바꾸기 전에, 큰 문서면 관리자인지 확인한다 */
    private void checkAdmin(int chunks, Runnable adminCheck) {
        if (chunks >= adminMinChunks) {
            adminCheck.run();
        }
    }

    private static String docType(String type) {
        if (type == null || type.isBlank() || type.equalsIgnoreCase("text")) {
            return null;
        }
        if (type.equalsIgnoreCase(LawChunker.DOC_TYPE)) {
            return LawChunker.DOC_TYPE;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "type 은 text 또는 law 입니다: " + type);
    }

    /**
     * 원본 하나를 청크로 나눈다. 같은 입력이면 항상 같은 청크와 같은 id 가 나온다
     * (ragbatch 에도 같은 코드가 있다. 둘이 다르면 재시작·재업로드 때 청크가 중복되므로 함께 바꾼다).
     */
    public static List<Document> chunksOf(String name, int version, String text, String hash, Instant uploadedAt) {
        Map<String, Object> metadata = Map.of(
                "source", name,
                "uploaded_at", uploadedAt.toString(),
                "version", version,
                "content_hash", hash);
        List<Document> split = SPLITTER.apply(List.of(new Document(text, metadata)));
        List<Document> chunks = new java.util.ArrayList<>(split.size());
        for (int i = 0; i < split.size(); i++) {
            Document d = split.get(i);
            String id = UUID.nameUUIDFromBytes((name + "\u0000" + version + "\u0000" + i).getBytes(StandardCharsets.UTF_8))
                    .toString();
            chunks.add(Document.builder().id(id).text(d.getText()).metadata(d.getMetadata()).build());
        }
        return chunks;
    }

    /** 문서 이름은 NFC 로 (Mac 파일명은 한글이 자모로 분리된 NFD 라서 검색·비교가 어긋남) */
    public static String normalizeName(String source) {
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
        RESTORED,
        /** 청크가 많아 원본만 저장하고 배치 대기열에 넣음 (jobId 로 진행 상태 조회) */
        QUEUED
    }

    /**
     * @param source         정규화한 문서 이름
     * @param version        원본 버전
     * @param chunks         지금 벡터 테이블에 있는 이 문서의 청크 수
     * @param replacedChunks 이번에 지우고 교체한 이전 청크 수 (QUEUED 면 배치가 끝난 뒤 교체될 청크 수)
     * @param jobId          QUEUED 일 때 대기열(ingest_request) id
     * @param law            법령일 때 조문·항 변경 내역 (일반 문서는 null)
     */
    public record IngestResult(String source, int version, int chunks, int replacedChunks, Status status, Long jobId,
                               LawChanges law) {
    }

    /**
     * 법령 등록 때 조문·항 단위 변경 내역.
     *
     * @param added     새로 생긴 조·항 (insert)
     * @param updated   내용이 바뀐 조·항 (같은 행을 update, 다시 임베딩)
     * @param unchanged 그대로인 조·항 (임베딩 없이 메타데이터만)
     * @param removed   없어진 조·항 (delete)
     */
    public record LawChanges(int added, int updated, int unchanged, int removed) {
    }
}
