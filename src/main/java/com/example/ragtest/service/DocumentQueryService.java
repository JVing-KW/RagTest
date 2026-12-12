package com.example.ragtest.service;

import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

/**
 * 등록된 문서 조회·삭제. vector_store 의 청크를 parent_document_id(문서 하나) 단위로 묶어서 다룬다.
 * VectorStore 인터페이스에는 "목록" 기능이 없어 JdbcTemplate 으로 직접 조회한다.
 */
@Service
@RequiredArgsConstructor
public class DocumentQueryService {

    /** 예전에 parent_document_id 없이 넣은 청크는 id 자체를 문서 id 로 쓴다 */
    private static final String DOC_ID = "coalesce(metadata->>'parent_document_id', id::text)";

    private final JdbcTemplate jdbc;

    public List<DocumentSummary> list() {
        return jdbc.query("""
                select %s as doc_id,
                       min(metadata->>'source') as source,
                       count(*) as chunks,
                       sum(length(content)) as chars,
                       min(metadata->>'uploaded_at') as uploaded_at
                from vector_store
                group by 1
                order by min(metadata->>'uploaded_at') desc nulls last, 2
                """.formatted(DOC_ID),
                (rs, i) -> new DocumentSummary(
                        rs.getString("doc_id"),
                        rs.getString("source"),
                        rs.getInt("chunks"),
                        rs.getLong("chars"),
                        rs.getString("uploaded_at") == null ? null : Instant.parse(rs.getString("uploaded_at"))));
    }

    /** 문서의 청크를 순서대로 */
    public List<Chunk> chunks(String documentId) {
        return jdbc.query("""
                select id::text as id, content, (metadata->>'chunk_index')::int as chunk_index
                from vector_store
                where %s = ?
                order by chunk_index nulls first
                """.formatted(DOC_ID),
                (rs, i) -> new Chunk(rs.getString("id"), (Integer) rs.getObject("chunk_index"), rs.getString("content")),
                documentId);
    }

    /** 문서의 청크를 모두 지우고 지운 수를 반환한다 */
    public int delete(String documentId) {
        return jdbc.update("delete from vector_store where %s = ?".formatted(DOC_ID), documentId);
    }

    public record DocumentSummary(String id, String source, int chunks, long chars, Instant uploadedAt) {
    }

    public record Chunk(String id, Integer index, String content) {
    }
}
