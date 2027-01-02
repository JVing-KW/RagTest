package com.example.ragtest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

import com.example.ragtest.document.DocumentRaw;
import com.example.ragtest.document.DocumentRawRepository;
import com.example.ragtest.llm.OllamaHealth;
import com.example.ragtest.service.DocumentIngestionService.IngestResult;
import com.example.ragtest.service.DocumentIngestionService.Status;

/** DB·Ollama 없이 원본 버전 관리와 청크 교체 흐름만 확인하는 단위 테스트. */
class DocumentIngestionServiceTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final DocumentRawRepository rawRepository = mock(DocumentRawRepository.class);
    private final DocumentQueryService queryService = mock(DocumentQueryService.class);
    private final IngestQueueService queue = mock(IngestQueueService.class);
    private final OllamaHealth ollamaHealth = mock(OllamaHealth.class);
    private final DocumentIngestionService service = new DocumentIngestionService(vectorStore, rawRepository, queryService, queue, ollamaHealth, 9, 9);

    DocumentIngestionServiceTest() {
        when(rawRepository.save(any(DocumentRaw.class))).thenAnswer(i -> i.getArgument(0));
        when(ollamaHealth.isUp()).thenReturn(true);
        when(queue.enqueue(anyString(), anyInt(), anyInt())).thenReturn(7L);
        when(rawRepository.findFirstByDocKeyOrderByVersionDesc(anyString())).thenReturn(Optional.empty());
    }

    @Test
    void 처음_올리면_원본을_v1로_저장하고_청크를_만든다() {
        IngestResult result = service.ingest("듄은 프랭크 허버트의 SF 소설을 원작으로 한 영화다. ".repeat(60), "듄.txt");

        assertThat(result.status()).isEqualTo(Status.CREATED);
        assertThat(result.version()).isEqualTo(1);
        assertThat(result.replacedChunks()).isZero();

        ArgumentCaptor<DocumentRaw> raw = ArgumentCaptor.forClass(DocumentRaw.class);
        verify(rawRepository).save(raw.capture());
        assertThat(raw.getValue().getDocKey()).isEqualTo("듄.txt");
        assertThat(raw.getValue().getContentHash()).hasSize(64);
        assertThat(raw.getValue().isLatest()).isTrue();

        List<Document> chunks = addedChunks();
        assertThat(result.chunks()).isGreaterThan(1).isEqualTo(chunks.size());
        assertThat(chunks).allSatisfy(d -> assertThat(d.getMetadata())
                .containsEntry("source", "듄.txt")
                .containsEntry("version", 1)
                .containsEntry("content_hash", raw.getValue().getContentHash()));
    }

    @Test
    void 같은_내용을_다시_올리면_아무것도_바꾸지_않는다() {
        String content = "짧은 메모입니다.";
        latestIs(DocumentRaw.of("메모.txt", 2, content, DocumentIngestionService.sha256(content)));
        when(queryService.countBySource("메모.txt")).thenReturn(1);
        when(queryService.countBySourceAndVersion("메모.txt", 2)).thenReturn(1);

        IngestResult result = service.ingest(content, "메모.txt");

        assertThat(result.status()).isEqualTo(Status.UNCHANGED);
        assertThat(result.version()).isEqualTo(2);
        assertThat(result.chunks()).isEqualTo(1);
        verify(rawRepository, never()).save(any());
        verify(queryService, never()).deleteBySource(anyString());
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void 줄바꿈과_줄끝_공백만_다르면_같은_내용으로_본다() {
        String saved = DocumentIngestionService.normalizeContent("첫 줄\n둘째 줄");
        latestIs(DocumentRaw.of("메모.txt", 1, saved, DocumentIngestionService.sha256(saved)));
        when(queryService.countBySource("메모.txt")).thenReturn(1);
        when(queryService.countBySourceAndVersion("메모.txt", 1)).thenReturn(1);

        IngestResult result = service.ingest("﻿첫 줄   \r\n둘째 줄\r\n", "메모.txt");

        assertThat(result.status()).isEqualTo(Status.UNCHANGED);
    }

    @Test
    void 내용이_바뀌면_새_버전으로_저장하고_이전_청크를_교체한다() {
        DocumentRaw previous = DocumentRaw.of("규정.md", 1, "옛 휴가 규정입니다.", DocumentIngestionService.sha256("옛 휴가 규정입니다."));
        latestIs(previous);
        when(queryService.deleteBySource("규정.md")).thenReturn(3);

        IngestResult result = service.ingest("새 휴가 규정입니다.", "규정.md");

        assertThat(result.status()).isEqualTo(Status.UPDATED);
        assertThat(result.version()).isEqualTo(2);
        assertThat(result.replacedChunks()).isEqualTo(3);
        assertThat(previous.isLatest()).isFalse();
        verify(queryService).deleteBySource("규정.md");
        assertThat(addedChunks()).singleElement().satisfies(d -> {
            assertThat(d.getText()).isEqualTo("새 휴가 규정입니다.");
            assertThat(d.getMetadata()).containsEntry("version", 2);
        });
    }

    @Test
    void 원본은_같은데_청크가_지워졌으면_버전은_두고_청크만_다시_만든다() {
        latestIs(DocumentRaw.of("메모.txt", 4, "다시 만들 메모 내용", DocumentIngestionService.sha256("다시 만들 메모 내용")));
        when(queryService.countBySource("메모.txt")).thenReturn(0);

        IngestResult result = service.ingest("다시 만들 메모 내용", "메모.txt");

        assertThat(result.status()).isEqualTo(Status.RESTORED);
        assertThat(result.version()).isEqualTo(4);
        verify(rawRepository, never()).save(any());
        assertThat(addedChunks()).hasSize(1);
    }

    @Test
    void 원본_테이블이_생기기_전에_올린_같은_이름의_청크도_교체한다() {
        when(queryService.deleteBySource("이력서.txt")).thenReturn(10);

        IngestResult result = service.ingest("새로 고친 이력서 내용", "이력서.txt");

        assertThat(result.status()).isEqualTo(Status.UPDATED);
        assertThat(result.version()).isEqualTo(1);
        assertThat(result.replacedChunks()).isEqualTo(10);
    }

    @Test
    void Mac_파일명_NFD는_NFC로_바꿔서_같은_문서로_본다() {
        String nfd = java.text.Normalizer.normalize("포트폴리오.md", java.text.Normalizer.Form.NFD);

        IngestResult result = service.ingest("포트폴리오 내용입니다.", nfd);

        assertThat(result.source()).isEqualTo("포트폴리오.md");
        verify(rawRepository).findFirstByDocKeyOrderByVersionDesc("포트폴리오.md");
    }

    @Test
    void 너무_짧아_청크가_없으면_거절하고_아무것도_바꾸지_않는다() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.ingest("짧음", "메모.txt"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("너무 짧아");
        verify(rawRepository, never()).save(any());
        verify(queryService, never()).deleteBySource(anyString());
        verify(vectorStore, never()).add(anyList());
    }

    // ------------------------------------------------------------------ 도우미

    private void latestIs(DocumentRaw raw) {
        when(rawRepository.findFirstByDocKeyOrderByVersionDesc(raw.getDocKey())).thenReturn(Optional.of(raw));
    }

    @SuppressWarnings("unchecked")
    private List<Document> addedChunks() {
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        return captor.getValue();
    }

    /** 청크가 9개 이상 나오는 긴 글 (문단마다 내용이 달라야 청크가 나뉜다) */
    private static String longText(int paragraphs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= paragraphs; i++) {
            sb.append("제").append(i).append("장. ")
                    .append(("배치 처리 시험용 문단 " + i + " 입니다. 임베딩과 저장을 나눠서 하는지 확인합니다. ").repeat(25))
                    .append("\n\n");
        }
        return sb.toString();
    }

    @Test
    void 청크가_기준_이상이면_원본만_저장하고_배치로_넘긴다() {
        String content = longText(12);

        IngestResult result = service.ingest(content, "긴문서.txt");

        assertThat(result.status()).isEqualTo(Status.QUEUED);
        assertThat(result.chunks()).isGreaterThanOrEqualTo(9);
        assertThat(result.jobId()).isEqualTo(7L);
        verify(rawRepository).save(any(DocumentRaw.class));
        verify(queue).enqueue("긴문서.txt", 1, result.chunks());
        verify(queryService, never()).deleteBySource(anyString());
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void 배치가_중간에_실패해_청크가_모자라면_같은_내용이어도_다시_만든다() {
        String content = longText(12);
        String text = DocumentIngestionService.normalizeContent(content);
        latestIs(DocumentRaw.of("긴문서.txt", 1, text, DocumentIngestionService.sha256(text)));
        when(queryService.countBySource("긴문서.txt")).thenReturn(4);
        when(queryService.countBySourceAndVersion("긴문서.txt", 1)).thenReturn(4);

        IngestResult result = service.ingest(content, "긴문서.txt");

        assertThat(result.status()).isEqualTo(Status.QUEUED);
        assertThat(result.version()).isEqualTo(1);
        verify(rawRepository, never()).save(any());
    }

    @Test
    void 청크_id는_이름_버전_순번으로_정해져_다시_나눠도_같다() {
        String text = DocumentIngestionService.normalizeContent(longText(12));
        java.time.Instant at = java.time.Instant.parse("2026-12-20T00:00:00Z");

        List<Document> first = DocumentIngestionService.chunksOf("긴문서.txt", 3, text, "h", at);
        List<Document> again = DocumentIngestionService.chunksOf("긴문서.txt", 3, text, "h", at);
        List<Document> nextVersion = DocumentIngestionService.chunksOf("긴문서.txt", 4, text, "h", at);

        assertThat(again).extracting(Document::getId).isEqualTo(first.stream().map(Document::getId).toList());
        assertThat(nextVersion.getFirst().getId()).isNotEqualTo(first.getFirst().getId());
        assertThat(first).extracting(Document::getId).doesNotHaveDuplicates();
    }

    @Test
    void Colab이_꺼져_있으면_작은_문서는_거절하고_큰_문서는_대기열에_넣는다() {
        when(ollamaHealth.isUp()).thenReturn(false);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.ingest("짧은 메모입니다.", "메모.txt"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("503");
        verify(rawRepository, never()).save(any());

        IngestResult result = service.ingest(longText(12), "긴문서.txt");
        assertThat(result.status()).isEqualTo(Status.QUEUED);
    }

    @Test
    void 작은_새_버전을_바로_저장하면_대기_중인_이전_요청을_취소한다() {
        service.ingest("짧게 고친 새 버전입니다.", "긴문서.txt");

        verify(queue).cancelOpen("긴문서.txt");
    }

    // ---------------------------------------------------------------- 법령 (조문·항 단위)

    /** 법령 테스트는 바뀐 조·항이 20개 이상일 때만 배치로 보내는 서비스로 (예제는 9개) */
    private final DocumentIngestionService lawService =
            new DocumentIngestionService(vectorStore, rawRepository, queryService, queue, ollamaHealth, 20, 9);

    private static String law() throws java.io.IOException {
        return com.example.ragtest.law.LawChunkerTest.sample();
    }

    /** v1 이 이미 조문·항 단위로 들어가 있는 상태 */
    private String lawV1Stored() throws java.io.IOException {
        String text = law();
        latestIs(DocumentRaw.of("은하수.txt", 1, text, DocumentIngestionService.sha256(text), "law"));
        List<Document> v1 = com.example.ragtest.law.LawChunker.chunksOf("은하수.txt", 1, text, "x", java.time.Instant.now());
        when(queryService.chunkHashes("은하수.txt")).thenReturn(com.example.ragtest.law.LawChunkerTest.hashes(v1));
        return text;
    }

    @Test
    void 법령을_처음_올리면_조문_항마다_청크를_넣고_원본에_법령으로_표시한다() throws Exception {
        IngestResult result = lawService.ingest(law(), "은하수.txt", "law");

        assertThat(result.status()).isEqualTo(Status.CREATED);
        assertThat(result.chunks()).isEqualTo(9);
        assertThat(result.law()).isEqualTo(new DocumentIngestionService.LawChanges(9, 0, 0, 0));
        assertThat(addedChunks()).hasSize(9);
        ArgumentCaptor<DocumentRaw> raw = ArgumentCaptor.forClass(DocumentRaw.class);
        verify(rawRepository).save(raw.capture());
        assertThat(raw.getValue().getDocType()).isEqualTo("law");
        verify(queryService, never()).deleteBySource(anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void 개정본은_바뀐_조항만_임베딩해_같은_행을_고치고_없어진_조문은_지운다() throws Exception {
        String amended = lawV1Stored().replace("3년간", "5년간")
                .replace("제5조(벌칙) 제4조제2항을 위반한 자는 100만원 이하의 과태료에 처한다.\n", "");

        IngestResult result = lawService.ingest(amended, "은하수.txt", "law");

        assertThat(result.status()).isEqualTo(Status.UPDATED);
        assertThat(result.version()).isEqualTo(2);
        assertThat(result.law()).isEqualTo(new DocumentIngestionService.LawChanges(0, 1, 7, 1));
        List<Document> embedded = addedChunks();
        assertThat(embedded).singleElement().satisfies(d -> {
            assertThat(d.getId()).isEqualTo(com.example.ragtest.law.LawChunker.chunkId("은하수.txt", "제4조 제3항"));
            assertThat(d.getText()).contains("5년간");
            assertThat(d.getMetadata()).containsEntry("version", 2);
        });
        ArgumentCaptor<List<Document>> touched = ArgumentCaptor.forClass(List.class);
        verify(queryService).updateMetadata(touched.capture());
        assertThat(touched.getValue()).hasSize(7);
        verify(queryService).deleteByIds(List.of(com.example.ragtest.law.LawChunker.chunkId("은하수.txt", "제5조")));
        verify(queryService, never()).deleteBySource(anyString());
    }

    @Test
    void 같은_법령을_다시_올리면_아무것도_바꾸지_않는다() throws Exception {
        IngestResult result = lawService.ingest(lawV1Stored(), "은하수.txt", "law");

        assertThat(result.status()).isEqualTo(Status.UNCHANGED);
        verify(rawRepository, never()).save(any());
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void 바뀐_조항이_많으면_대기열에_넣고_벡터DB는_그대로_둔다() throws Exception {
        DocumentIngestionService small = new DocumentIngestionService(vectorStore, rawRepository, queryService, queue, ollamaHealth, 2, 9);
        String amended = lawV1Stored().replace("3년간", "5년간").replace("매일 한 번", "매일 두 번");

        IngestResult result = small.ingest(amended, "은하수.txt", "law");

        assertThat(result.status()).isEqualTo(Status.QUEUED);
        verify(queue).enqueue("은하수.txt", 2, 2);
        verify(vectorStore, never()).add(anyList());
        verify(queryService, never()).deleteByIds(any());
    }

    @Test
    void Colab이_꺼져_있으면_바뀐_조항이_적은_개정은_저장하기_전에_거절한다() throws Exception {
        String amended = lawV1Stored().replace("3년간", "5년간");
        when(ollamaHealth.isUp()).thenReturn(false);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> lawService.ingest(amended, "은하수.txt", "law"))
                .hasMessageContaining("503");
        verify(rawRepository, never()).save(any());
    }

    @Test
    void 조문이_없는_글을_법령으로_올리거나_모르는_type이면_400() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> lawService.ingest("그냥 메모입니다.", "메모.txt", "law"))
                .hasMessageContaining("400");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> lawService.ingest("내용", "메모.txt", "pdf"))
                .hasMessageContaining("400");
    }
}
