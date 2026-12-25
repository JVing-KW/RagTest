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

    /** 법령 청크가 바뀌었는지 알아보는 값: 문서마다 이름, 청크 수, 가장 낮은·높은 버전 */
    public String lawSignature() {
        return String.join("|", jdbc.queryForList("""
                select concat_ws(':', metadata->>'source', count(*),
                                 min((metadata->>'version')::int), max((metadata->>'version')::int))
                from %s
                where metadata->>'doc_type' = 'law'
                group by metadata->>'source'
                order by 1
                """.formatted(table), String.class));
    }

    /** 모든 법령의 조문·항 청크를 문서별로 조문 순서대로 */
    public List<LawReferenceExpander.LawChunk> lawChunks() {
        return jdbc.query("""
                select id::text as id, content,
                       metadata->>'source' as source,
                       metadata->>'parent_document_id' as parent_id,
                       (metadata->>'chunk_index')::int as chunk_index,
                       metadata->>'article' as article,
                       metadata->>'article_title' as article_title,
                       (metadata->>'paragraph')::int as paragraph,
                       metadata->>'heading' as heading
                from %s
                where metadata->>'doc_type' = 'law'
                order by 3, 5
                """.formatted(table),
                (rs, i) -> new LawReferenceExpander.LawChunk(
                        rs.getString("id"), rs.getString("source"), rs.getString("parent_id"), rs.getInt("chunk_index"),
                        rs.getString("article"), rs.getString("article_title"), rs.getInt("paragraph"),
                        rs.getString("heading"), rs.getString("content")));
    }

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
     * 질문에서 뽑은 낱말이 많이 들어 있는 청크부터 돌려준다. 드문 낱말일수록, 조문 제목이나 문서 이름에 있을수록
     * 순위가 높다. score(관련도)는 질문 낱말 가중치 중 그 청크에 들어 있는 비율 (아래 3-인자 메서드 참고).
     */
    public List<org.springframework.ai.document.Document> keywordSearch(String query, int topK) {
        return keywordSearch(query, null, topK);
    }

    /**
     * 이번 질문 + 직전 질문으로 키워드 검색 ("그 회사 대표는?" 같은 후속 질문용).
     * <ul>
     *   <li>이번 질문 낱말을 먼저 다 넣고, 직전 질문 낱말은 남은 자리(최대 8개까지)만 채운다</li>
     *   <li>이번 질문 낱말은 2점, 직전 질문 낱말은 1점</li>
     *   <li>이번 질문 낱말이 하나도 안 맞는 청크는 빼서, 앞 대화 주제의 문서가 끼어들지 않게 한다</li>
     * </ul>
     * 돌려주는 score(관련도, 0~1)는 순위 점수와 따로 계산한다: 이번 질문 낱말의 가중치(IDF) 합 중
     * 본문·조문 제목·문서 이름 어디에든 들어 있는 낱말의 비율. 문서에 없는 낱말도 합에는 넣는다.
     * 이번 질문 낱말이 없으면 직전 질문 낱말로 계산한다.
     * 벡터 유사도와 값의 분포가 달라서 기준도 따로 둔다(rag.keyword-similarity-threshold).
     */
    public List<org.springframework.ai.document.Document> keywordSearch(String query, String previousQuestion, int topK) {
        List<String> primary = keywords(query);
        List<String> secondary = new java.util.ArrayList<>();
        for (String term : keywords(previousQuestion)) {
            if (primary.size() + secondary.size() >= MAX_KEYWORDS) {
                break;
            }
            if (!primary.contains(term)) {
                secondary.add(term);
            }
        }
        if (primary.isEmpty() && secondary.isEmpty()) {
            return List.of();
        }
        // 낱말마다 들어 있는 청크 수를 세서, 드문 낱말일수록 높은 점수(IDF). 어디에도 없는 낱말은 검색에서 뺀다
        List<String> all = new java.util.ArrayList<>(primary);
        all.addAll(secondary);
        java.util.Map<String, Double> weight = new java.util.HashMap<>();
        double absentWeight = idf(all, weight);
        List<String> asked = primary;
        primary = primary.stream().filter(weight::containsKey).toList();
        secondary = secondary.stream().filter(weight::containsKey).toList();
        if (primary.isEmpty() && secondary.isEmpty()) {
            return List.of();
        }

        // 점수 = Σ 낱말 가중치 × (본문 1 + 조문 제목 1 + 문서 이름 1) × (이번 질문 2, 직전 질문 1)
        StringBuilder score = new StringBuilder("0");
        StringBuilder primaryHits = new StringBuilder("0");
        List<Object> args = new java.util.ArrayList<>();
        for (String term : primary) {
            double w = weight.get(term) * 2;
            score.append(String.format(java.util.Locale.ROOT, " + %.4f * ((case when content ilike ? escape '\\' then 1 else 0 end)", w))
                    .append(" + (case when metadata->>'article_title' ilike ? escape '\\' then 1 else 0 end)")
                    .append(" + (case when metadata->>'source' ilike ? escape '\\' then 1 else 0 end))");
            primaryHits.append(" + (case when content ilike ? escape '\\' then 1 else 0 end)");
            args.add(like(term));
            args.add(like(term));
            args.add(like(term));
        }
        for (String term : secondary) {
            double w = weight.get(term);
            score.append(String.format(java.util.Locale.ROOT, " + %.4f * ((case when content ilike ? escape '\\' then 1 else 0 end)", w))
                    .append(" + (case when metadata->>'article_title' ilike ? escape '\\' then 1 else 0 end)")
                    .append(" + (case when metadata->>'source' ilike ? escape '\\' then 1 else 0 end))");
            args.add(like(term));
            args.add(like(term));
            args.add(like(term));
        }
        for (String term : primary) {
            args.add(like(term));
        }
        // 관련도: 이번 질문(없으면 직전 질문) 낱말 가중치 중 청크에 들어 있는 비율
        List<String> coverTerms = primary.isEmpty() ? secondary : primary;
        StringBuilder coverage = new StringBuilder("0");
        // 문서에 없는 낱말도 분모에는 넣는다. 빼면 "손흥민 어느 팀이야?" 가 "어느" 만 맞아도 관련도 1.0 이 된다
        long absent = primary.isEmpty() ? 0 : asked.size() - primary.size();
        double coverTotal = absent * absentWeight;
        for (String term : coverTerms) {
            double w = weight.get(term);
            coverage.append(String.format(java.util.Locale.ROOT, " + %.4f * (case when content ilike ? escape '\\' ", w))
                    .append("or metadata->>'article_title' ilike ? escape '\\' ")
                    .append("or metadata->>'source' ilike ? escape '\\' then 1 else 0 end)");
            args.add(like(term));
            args.add(like(term));
            args.add(like(term));
            coverTotal += w;
        }
        // 이번 질문에서 낱말을 하나도 못 뽑았으면(예: "그건?") 직전 질문 낱말만으로 찾는다
        String filter = primary.isEmpty() ? "score > 0" : "primary_hits > 0";
        args.add(topK);
        String sql = """
                select * from (
                    select id::text as id, content,
                           metadata->>'source' as source,
                           metadata->>'parent_document_id' as parent_id,
                           metadata->>'chunk_index' as chunk_index,
                           (%s) as score,
                           (%s) as primary_hits,
                           (%s) as coverage
                    from %s
                ) t
                where %s
                order by score desc, length(content)
                limit ?
                """.formatted(score, primaryHits, coverage, table, filter);
        double coverMax = coverTotal;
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
                    .score(Math.min(1.0, rs.getDouble("coverage") / coverMax))
                    .build();
        }, args.toArray());
    }

    /**
     * 낱말 → log(전체 청크 수 / 그 낱말이 든 청크 수) + 1 을 weights 에 넣는다. 어떤 청크에도 없는 낱말은 넣지 않는다.
     * @return 문서에 없는 낱말의 가중치 (청크 하나에만 있는 낱말과 같게)
     */
    private double idf(List<String> terms, java.util.Map<String, Double> weights) {
        StringBuilder cols = new StringBuilder("count(*) as n");
        for (int i = 0; i < terms.size(); i++) {
            cols.append(", count(*) filter (where content ilike ? escape '\\') as d").append(i);
        }
        Object[] args = terms.stream().map(DocumentQueryService::like).toArray();
        return jdbc.queryForObject("select %s from %s".formatted(cols, table), (rs, row) -> {
            long n = rs.getLong("n");
            for (int i = 0; i < terms.size(); i++) {
                long d = rs.getLong("d" + i);
                if (d > 0) {
                    weights.put(terms.get(i), Math.log((double) n / d) + 1);
                }
            }
            return Math.log(Math.max(n, 1)) + 1;
        }, args);
    }

    private static final int MAX_KEYWORDS = 8;

    private static String like(String term) {
        return "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static final java.util.Set<String> STOPWORDS = java.util.Set.of(
            "알려줘", "알려주세요", "알려", "뭐야", "뭐지", "무엇", "무엇인가요", "어떤", "어떻게", "대해", "대해서",
            "해줘", "해주세요", "있어", "있나요", "있는", "누구", "언제", "어디", "무슨", "그리고", "그럼", "정리",
            "설명", "요약", "받아", "받나요", "받는", "되나요", "돼요", "하나요", "the", "and", "what", "how");
    private static final java.util.regex.Pattern PARTICLE = java.util.regex.Pattern.compile(
            "(에서|으로|에게|한테|이랑|까지|부터|처럼|보다|의|은|는|이|가|을|를|에|와|과|도|로|랑|만)$");
    /** 처벌돼 → 처벌, 가능한가요 → 가능 */
    private static final java.util.regex.Pattern ENDING = java.util.regex.Pattern.compile(
            "(되나요|하나요|인가요|한가요|돼요|해요|되나|되니|돼)$");
    /** 사기죄 → 사기, 예비범 → 예비 (조문에는 "제347조(사기)", "예비 또는 음모" 처럼 적혀 있다) */
    private static final java.util.regex.Pattern CRIME = java.util.regex.Pattern.compile("(죄|범)$");

    /** 질문에서 검색에 쓸 낱말을 뽑는다: 2글자 이상, 조사·어미·"죄/범" 떼기, 흔한 말 빼기, 최대 8개 */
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
            if (term.length() >= 3) {
                term = ENDING.matcher(term).replaceFirst("");
            }
            if (term.length() >= 3) {
                term = CRIME.matcher(term).replaceFirst("");
            }
            if (term.length() >= 2 && !STOPWORDS.contains(term) && !STOPWORDS.contains(raw)) {
                terms.add(term);
            }
            if (terms.size() == MAX_KEYWORDS) {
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
