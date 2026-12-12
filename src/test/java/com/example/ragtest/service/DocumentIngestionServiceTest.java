package com.example.ragtest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

/** DB·Ollama 없이 청크 분할과 저장 호출만 확인하는 단위 테스트. */
class DocumentIngestionServiceTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final DocumentIngestionService service = new DocumentIngestionService(vectorStore);

    @Test
    void 긴_문서는_여러_청크로_나뉘고_모두_source를_가진다() {
        String content = "듄은 프랭크 허버트의 SF 소설을 원작으로 한 영화다. ".repeat(300);

        int count = service.ingest(content, "듄.txt");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        List<Document> chunks = captor.getValue();

        assertThat(count).isGreaterThan(1).isEqualTo(chunks.size());
        assertThat(chunks).allSatisfy(d -> assertThat(d.getMetadata()).containsEntry("source", "듄.txt"));
    }

    @Test
    void 짧은_문서는_청크_하나로_저장된다() {
        int count = service.ingest("짧은 메모입니다.", "메모");

        assertThat(count).isEqualTo(1);
    }
}
