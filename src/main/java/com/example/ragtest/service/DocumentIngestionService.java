package com.example.ragtest.service;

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

    /** 텍스트를 청크로 나눠 임베딩한 뒤 pgvector에 저장한다. 생성된 청크 수를 반환한다. */
    public int ingest(String content, String source) {
        List<Document> chunks = splitter.apply(List.of(new Document(content, Map.of("source", source))));
        vectorStore.add(chunks);
        return chunks.size();
    }
}
