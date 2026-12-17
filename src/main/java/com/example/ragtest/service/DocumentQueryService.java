package com.example.ragtest.service;

import java.text.Normalizer;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 등록된 문서 조회·삭제. 벡터 테이블의 청크를 parent_document_id(문서 하나) 단위로 묶어서 다룬다.
 * VectorStore 인터페이스에는 "목록" 기능이 없어 JdbcTemplate 으로 직접 조회한다.
 */
@Service
public class DocumentQueryService {

    /** 예전에 parent_document_id 없이 넣은 청크는 id 자체를 문서 id 로 쓴다 */
    private static final String DOC_ID = "coalesce(metadata->>'parent_document_id', id::text)";

    private final JdbcTemplate jdbc;
    private final String table;

    public DocumentQueryService(JdbcTemplate jdbc,
                                @Value("${spring.ai.vectorstore.pgvector.table-name}") String table) {
        // SQL 에 직접 끼워 넣으므로 테이블 이름으로 쓸 수 있는 글자만 받는다
        if (!table.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) {
            throw new IllegalArgumentException("벡터 테이블 이름이 올바르지 않습니다: " + table);
        }
        this.jdbc = jdbc;
        this.table = table;
    }

    public List<DocumentSummary> list() {
        return jdbc.query("""
                select %s as doc_id,
                       min(metadata->>'source') as source,
                       count(*) as chunks,
                       sum(length(content)) as chars,
                       min(metadata->>'uploaded_at') as uploaded_at
                from %s
                group by 1
                order by min(metadata->>'uploaded_at') desc nulls last, 2
                """.formatted(DOC_ID, table),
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
                from %s
                where %s = ?
                order by chunk_index nulls first
                """.formatted(table, DOC_ID),
                (rs, i) -> new Chunk(rs.getString("id"), (Integer) rs.getObject("chunk_index"), rs.getString("content")),
                documentId);
    }

    /** 문서의 청크를 모두 지우고 지운 수를 반환한다 */
    public int delete(String documentId) {
        return jdbc.update("delete from %s where %s = ?".formatted(table, DOC_ID), documentId);
    }

    /** 이름(source)이 같은 청크 수. 이름은 NFC 로 비교하되, 예전에 NFD 로 들어간 청크도 함께 센다 */
    public int countBySource(String source) {
        Integer n = jdbc.queryForObject("select count(*) from %s where metadata->>'source' in (?, ?)".formatted(table),
                Integer.class, nfc(source), nfd(source));
        return n == null ? 0 : n;
    }

    /** 이름(source)이 같은 청크를 모두 지우고 지운 수를 반환한다 (새 버전으로 교체할 때) */
    public int deleteBySource(String source) {
        return jdbc.update("delete from %s where metadata->>'source' in (?, ?)".formatted(table), nfc(source), nfd(source));
    }

    private static String nfc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    private static String nfd(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD);
    }

    public record DocumentSummary(String id, String source, int chunks, long chars, Instant uploadedAt) {
    }

    public record Chunk(String id, Integer index, String content) {
    }
}
