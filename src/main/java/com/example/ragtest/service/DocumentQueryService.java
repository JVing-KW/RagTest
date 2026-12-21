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
    /** 이 문서의 청크 중 metadata.version 이 주어진 버전인 것의 수 */
    public int countBySourceAndVersion(String source, int version) {
        Integer n = jdbc.queryForObject(
                "select count(*) from %s where metadata->>'source' in (?, ?) and metadata->>'version' = ?".formatted(table),
                Integer.class, nfc(source), nfd(source), String.valueOf(version));
        return n == null ? 0 : n;
    }

    public int deleteBySource(String source) {
        return jdbc.update("delete from %s where metadata->>'source' in (?, ?)".formatted(table), nfc(source), nfd(source));
    }

    // ---------------------------------------------------------------- 법령 (조문·항 단위로 고치기)

    /** 이 문서의 청크 id → chunk_hash (조문·항 단위 청크가 아니면 hash 는 null) */
    public java.util.Map<String, String> chunkHashes(String source) {
        java.util.Map<String, String> hashes = new java.util.HashMap<>();
        jdbc.query("select id::text as id, metadata->>'chunk_hash' as hash from %s where metadata->>'source' in (?, ?)"
                        .formatted(table),
                rs -> {
                    hashes.put(rs.getString("id"), rs.getString("hash"));
                }, nfc(source), nfd(source));
        return hashes;
    }

    /** 내용(임베딩)은 그대로 두고 메타데이터만 바꾼다. 이미 같으면 건드리지 않는다. @return 바꾼 행 수 */
    public int updateMetadata(List<org.springframework.ai.document.Document> chunks) {
        if (chunks.isEmpty()) {
            return 0;
        }
        int[] counts = jdbc.batchUpdate(
                "update %s set metadata = ?::json where id = ?::uuid and metadata::jsonb is distinct from ?::jsonb"
                        .formatted(table),
                chunks.stream().map(d -> {
                    String json = com.example.ragtest.law.LawChunker.metadataJson(d.getMetadata());
                    return new Object[]{json, d.getId(), json};
                }).toList());
        return java.util.Arrays.stream(counts).map(c -> Math.max(c, 0)).sum();
    }

    public int deleteByIds(java.util.Collection<String> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        int[] counts = jdbc.batchUpdate("delete from %s where id = ?::uuid".formatted(table),
                ids.stream().map(id -> new Object[]{id}).toList());
        return java.util.Arrays.stream(counts).map(c -> Math.max(c, 0)).sum();
    }

    /**
     * 임베딩 없이 하는 키워드 검색 (Colab 이 꺼져 질문을 임베딩할 수 없을 때 쓴다).
     * 질문에서 뽑은 낱말이 많이 들어 있는 청크부터 돌려준다. score 는 맞은 낱말 수 / 전체 낱말 수.
     */
    public List<org.springframework.ai.document.Document> keywordSearch(String query, int topK) {
        List<String> terms = keywords(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        StringBuilder hits = new StringBuilder();
        List<Object> args = new java.util.ArrayList<>();
        for (String term : terms) {
            hits.append(hits.isEmpty() ? "" : " + ").append("(case when content ilike ? escape '\\' then 1 else 0 end)");
            args.add("%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        args.add(topK);
        String sql = """
                select * from (
                    select id::text as id, content,
                           metadata->>'source' as source,
                           metadata->>'parent_document_id' as parent_id,
                           metadata->>'chunk_index' as chunk_index,
                           (%s) as hits
                    from %s
                ) t
                where hits > 0
                order by hits desc, length(content)
                limit ?
                """.formatted(hits, table);
        double total = terms.size();
        return jdbc.query(sql, (rs, i) -> {
            java.util.Map<String, Object> metadata = new java.util.HashMap<>();
            metadata.put("source", rs.getString("source") == null ? "unknown" : rs.getString("source"));
            if (rs.getString("parent_id") != null) {
                metadata.put("parent_document_id", rs.getString("parent_id"));
            }
            if (rs.getString("chunk_index") != null) {
                metadata.put("chunk_index", Integer.parseInt(rs.getString("chunk_index")));
            }
            return org.springframework.ai.document.Document.builder()
                    .id(rs.getString("id"))
                    .text(rs.getString("content"))
                    .metadata(metadata)
                    .score(rs.getInt("hits") / total)
                    .build();
        }, args.toArray());
    }

    private static final java.util.Set<String> STOPWORDS = java.util.Set.of(
            "알려줘", "알려주세요", "알려", "뭐야", "뭐지", "무엇", "무엇인가요", "어떤", "어떻게", "대해", "대해서",
            "해줘", "해주세요", "있어", "있나요", "있는", "누구", "언제", "어디", "무슨", "그리고", "그럼", "정리",
            "설명", "요약", "the", "and", "what", "how");
    private static final java.util.regex.Pattern PARTICLE = java.util.regex.Pattern.compile(
            "(에서|으로|에게|한테|이랑|까지|부터|처럼|보다|의|은|는|이|가|을|를|에|와|과|도|로|랑|만)$");

    /** 질문에서 검색에 쓸 낱말을 뽑는다: 2글자 이상, 조사 떼기, 흔한 말 빼기, 최대 8개 */
    static List<String> keywords(String query) {
        if (query == null) {
            return List.of();
        }
        java.util.LinkedHashSet<String> terms = new java.util.LinkedHashSet<>();
        for (String raw : nfc(query).toLowerCase().split("[^\\p{L}\\p{N}]+")) {
            String term = raw;
            if (term.length() >= 3) {
                term = PARTICLE.matcher(term).replaceFirst("");
            }
            if (term.length() >= 2 && !STOPWORDS.contains(term) && !STOPWORDS.contains(raw)) {
                terms.add(term);
            }
            if (terms.size() == 8) {
                break;
            }
        }
        return List.copyOf(terms);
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
