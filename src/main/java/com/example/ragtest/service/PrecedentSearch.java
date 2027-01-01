package com.example.ragtest.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.example.ragtest.config.RagProperties;

/**
 * 대법원 판례를 찾아 검색 결과 뒤에 붙인다. 판례는 문서와 다른 테이블에 있어서 조문·문서 검색 순위와 문서 목록에 영향을 주지 않는다.
 * <p>
 * 벡터 검색만 한다. 판례 문장은 길고 일상적인 말과 달라서 키워드 검색으로는 절반 넘게 놓친다 (PrecedentKeywordEvalTest).
 * 그래서 질문을 임베딩할 수 없으면(Colab 과 Mac 이 모두 꺼짐) 판례 없이 원래 결과를 그대로 돌려준다. 실패해도 마찬가지다.
 */
@Service
public class PrecedentSearch {

    public static final String DOC_TYPE = "prec";

    private static final Logger log = LoggerFactory.getLogger(PrecedentSearch.class);
    /** 보기로 나눌 수 없는 긴 질문은 어떤 판례와도 점수가 높게 나와(900자 질문에서 상관없는 판례가 0.77) 찾지 않는다 */
    private static final int MAX_WHOLE_CHARS = 600;
    private static final Pattern KOREAN_ITEM = Pattern.compile("(?m)^\\s*[ㄱ-ㅎ]\\s*[.)]\\s*");
    private static final Pattern NUMBER_ITEM = Pattern.compile("(?m)^\\s*[①-⑩]\\s*");
    private static final Pattern PREVIOUS = Pattern.compile("(?s)\\n\\n\\(직전 질문: .*\\)\\s*$");

    private final JdbcTemplate jdbc;
    private final RagProperties.Precedent settings;

    public PrecedentSearch(JdbcTemplate jdbc, RagProperties properties) {
        this.jdbc = jdbc;
        this.settings = properties.precedent();
        // SQL 에 직접 끼워 넣으므로 테이블 이름으로 쓸 수 있는 글자만 받는다
        if (!settings.table().matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) {
            throw new IllegalArgumentException("판례 테이블 이름이 올바르지 않습니다: " + settings.table());
        }
    }

    /** @param embed 문장들을 문서와 같은 모델로 임베딩한다. 지금 할 수 없으면 빈 값 */
    public List<Document> append(String question, List<Document> found, Function<List<String>, Optional<List<float[]>>> embed) {
        if (!settings.enabled()) {
            return found;
        }
        List<String> queries = queries(question);
        if (queries.isEmpty()) {
            return found;
        }
        try {
            Optional<List<float[]>> vectors = embed.apply(queries);
            if (vectors.isEmpty()) {
                return found;
            }
            // 보기별로 찾을 때는 보기마다 가장 가까운 하나씩
            boolean items = queries.size() > 1;
            Map<String, Document> best = new LinkedHashMap<>();
            for (float[] vector : vectors.get()) {
                for (Document d : nearest(vector, items ? 1 : settings.maxResults())) {
                    best.merge(d.getId(), d, (a, b) -> a.getScore() >= b.getScore() ? a : b);
                }
            }
            List<Document> precedents = best.values().stream()
                    .sorted(Comparator.comparing(Document::getScore).reversed())
                    .limit(items ? settings.maxPerItems() : settings.maxResults()).toList();
            log.info("판례 검색: 질문 {}개로 {}건", queries.size(), precedents.size());
            if (precedents.isEmpty()) {
                return found;
            }
            List<Document> all = new ArrayList<>(found == null ? List.of() : found);
            all.addAll(precedents);
            return List.copyOf(all);
        } catch (RuntimeException e) {
            log.warn("판례 검색 실패 (나머지 검색 결과만 사용): {}", e.getMessage());
            return found;
        }
    }

    /**
     * 검색할 문장들. 보기가 둘 이상이면 보기마다 하나씩이고(ㄱ, ㄴ 이 있으면 그것만. ①, ② 는 "ㄱ, ㄴ" 같은 답 조합이다), 아니면 질문 전체.
     */
    static List<String> queries(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String current = PREVIOUS.matcher(question).replaceFirst("");
        List<String> items = split(current, KOREAN_ITEM);
        if (items.size() < 2) {
            items = split(current, NUMBER_ITEM);
        }
        if (items.size() >= 2) {
            return items;
        }
        return question.length() > MAX_WHOLE_CHARS ? List.of() : List.of(question.strip());
    }

    private static List<String> split(String text, Pattern marker) {
        List<String> items = new ArrayList<>();
        Matcher m = marker.matcher(text);
        int start = -1;
        while (m.find()) {
            if (start >= 0) {
                add(items, text.substring(start, m.start()));
            }
            start = m.end();
        }
        if (start >= 0) {
            add(items, text.substring(start));
        }
        return items;
    }

    private static void add(List<String> items, String item) {
        // 마지막 ㄱㄴㄷ 보기 뒤에 이어지는 답 조합(① ㄱ, ㄴ …)은 뗀다
        Matcher answers = NUMBER_ITEM.matcher(item);
        String text = (answers.find() ? item.substring(0, answers.start()) : item).strip();
        if (text.length() >= 10) {
            items.add(text);
        }
    }

    private List<Document> nearest(float[] vector, int limit) {
        String literal = Arrays.toString(vector);
        return jdbc.query("""
                select id::text as id, content, metadata->>'source' as source, metadata->>'case_no' as case_no,
                       1 - (embedding <=> ?::vector) as score
                from %s
                order by embedding <=> ?::vector
                limit ?
                """.formatted(settings.table()),
                (rs, i) -> {
                    Map<String, Object> metadata = new HashMap<>();
                    metadata.put("source", rs.getString("source"));
                    metadata.put("doc_type", DOC_TYPE);
                    metadata.put("case_no", rs.getString("case_no"));
                    return Document.builder().id(rs.getString("id")).text("[참고 판례]\n" + rs.getString("content"))
                            .metadata(metadata).score(rs.getDouble("score")).build();
                }, literal, literal, limit).stream()
                .filter(d -> d.getScore() >= settings.similarityThreshold()).toList();
    }
}
