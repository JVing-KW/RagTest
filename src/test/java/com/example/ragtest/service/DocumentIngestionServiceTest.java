package com.example.ragtest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
import com.example.ragtest.service.DocumentIngestionService.IngestResult;
import com.example.ragtest.service.DocumentIngestionService.Status;

/** DB·Ollama 없이 원본 버전 관리와 청크 교체 흐름만 확인하는 단위 테스트. */
class DocumentIngestionServiceTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final DocumentRawRepository rawRepository = mock(DocumentRawRepository.class);
    private final DocumentQueryService queryService = mock(DocumentQueryService.class);
    private final DocumentIngestionService service = new DocumentIngestionService(vectorStore, rawRepository, queryService);

    DocumentIngestionServiceTest() {
        when(rawRepository.save(any(DocumentRaw.class))).thenAnswer(i -> i.getArgument(0));
        when(rawRepository.findFirstByDocKeyOrderByVersionDesc(anyString())).thenReturn(Optional.empty());
    }

    @Test
    void 처음_올리면_원본을_v1로_저장하고_청크를_만든다() {
        IngestResult result = service.ingest("듄은 프랭크 허버트의 SF 소설을 원작으로 한 영화다. ".repeat(300), "듄.txt");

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
}
