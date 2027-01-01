package com.example.ragtest.service;

import java.util.List;
import java.util.Optional;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * 벡터 검색 결과에 관련 조문과 판례를 덧붙이는 VectorStore. QuestionAnswerAdvisor 는 검색과 프롬프트 채우기를 한 번에 해서
 * 그 사이에 끼어들 곳이 없으므로, 검색하는 쪽을 감싼다. 빈으로 등록하지 않는다 (문서 등록·에이전트는 원래 저장소를 쓴다).
 */
public class LawReferenceVectorStore implements VectorStore {

    private final VectorStore delegate;
    private final LawReferenceExpander expander;
    private final PrecedentSearch precedents;
    private final EmbeddingModel embeddingModel;

    public LawReferenceVectorStore(VectorStore delegate, LawReferenceExpander expander,
                                   PrecedentSearch precedents, EmbeddingModel embeddingModel) {
        this.delegate = delegate;
        this.expander = expander;
        this.precedents = precedents;
        this.embeddingModel = embeddingModel;
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        List<Document> found = expander.expand(request.getQuery(), delegate.similaritySearch(request));
        return precedents.append(request.getQuery(), found, texts -> Optional.of(embeddingModel.embed(texts)));
    }

    @Override
    public void add(List<Document> documents) {
        delegate.add(documents);
    }

    @Override
    public void delete(List<String> ids) {
        delegate.delete(ids);
    }

    @Override
    public void delete(Filter.Expression filter) {
        delegate.delete(filter);
    }
}
