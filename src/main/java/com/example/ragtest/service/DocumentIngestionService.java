package com.example.ragtest.service;

import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DocumentIngestionService {

    private final VectorStore vectorStore;
    private final TokenTextSplitter splitter = TokenTextSplitter.builder()
            .withChunkSize(500)
            .withChunkOverlap(50)
            .build();

    /**
     * 텍스트를 청크로 나눠 임베딩한 뒤 pgvector에 저장한다. 생성된 청크 수를 반환한다.
     * 문서 이름은 NFC 로 정규화한다 (Mac 파일명은 한글이 자모로 분리된 NFD 라서 검색·비교가 어긋남).
     * 같은 문서의 청크는 splitter 가 넣는 parent_document_id 로 묶인다.
     */
    public int ingest(String content, String source) {
        String name = Normalizer.normalize(source == null || source.isBlank() ? "이름 없음" : source.strip(),
                Normalizer.Form.NFC);
        Map<String, Object> metadata = Map.of("source", name, "uploaded_at", Instant.now().toString());
        List<Document> chunks = splitter.apply(List.of(new Document(content, metadata)));
        vectorStore.add(chunks);
        return chunks.size();
    }
}
