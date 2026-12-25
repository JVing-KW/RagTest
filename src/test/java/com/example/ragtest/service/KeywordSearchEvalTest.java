package com.example.ragtest.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 키워드 검색의 관련도 기준(rag.keyword-similarity-threshold)을 정하려고 실제 DB 에서 재는 평가. 읽기만 한다. LLM·임베딩은 쓰지 않는다.
 * 실행: ./gradlew test -Pintegration --tests '*KeywordSearchEvalTest' -i
 */
@Tag("integration")
class KeywordSearchEvalTest {

    private static final int TOP_K = 4;

    private record Result(String question, String expect, List<Document> found, int hit) {
    }

    @Test
    void 기준별로_찾은_정답과_섞인_청크를_센다() throws Exception {
        Properties env = new Properties();
        try (var in = Files.newBufferedReader(Path.of(".env"))) {
            env.load(in);
        }
        String url = "jdbc:postgresql://%s:%s/%s?sslmode=%s".formatted(env.getProperty("DB_HOST"),
                env.getProperty("DB_PORT", "5432"), env.getProperty("DB_NAME", "postgres"), env.getProperty("DB_SSLMODE", "require"));
        var dataSource = new SingleConnectionDataSource(url, env.getProperty("DB_USERNAME"), env.getProperty("DB_PASSWORD"), true);
        try {
            var search = new DocumentQueryService(new JdbcTemplate(dataSource),
                    env.getProperty("VECTOR_TABLE", "vector_store_bge_m3"));
            List<Result> results = new ArrayList<>();
            for (String file : List.of("questions.json", "questions-law.json")) {
                JsonNode cases = new ObjectMapper().readTree(Files.readString(Path.of("scripts/rag-eval", file)));
                for (JsonNode c : cases) {
                    results.add(run(search, c));
                }
            }
            report(results);
        } finally {
            dataSource.destroy();
        }
    }

    private static Result run(DocumentQueryService search, JsonNode c) {
        String question = c.get("q").asString();
        String expect = c.get("expect").isNull() ? null : c.get("expect").asString();
        String previous = c.has("previous") ? c.get("previous").asString() : null;
        List<Document> found = search.keywordSearch(question, previous, TOP_K);
        int hit = -1;
        for (int i = 0; expect != null && hit < 0 && i < found.size(); i++) {
            hit = found.get(i).getText().contains(expect) ? i : -1;
        }
        String scores = String.join(" ", found.stream().map(d -> "%.3f".formatted(d.getScore())).toList());
        System.out.printf("EVAL %s | %s | 정답 %s | [%s] | %s%n", expect == null ? "없음" : "있음", question,
                expect == null ? "-" : hit < 0 ? "못 찾음" : (hit + 1) + "위 %.2f".formatted(found.get(hit).getScore()),
                scores, DocumentQueryService.keywords(question));
        return new Result(question, expect, found, hit);
    }

    private static void report(List<Result> results) {
        long positives = results.stream().filter(r -> r.expect() != null).count();
        long negatives = results.size() - positives;
        for (int t = 20; t <= 60; t += t >= 30 && t < 40 ? 1 : 5) {
            double threshold = t / 100.0;
            long hits = results.stream().filter(r -> r.hit() >= 0 && r.found().get(r.hit()).getScore() >= threshold).count();
            long noisy = results.stream().filter(r -> r.expect() == null
                    && r.found().stream().anyMatch(d -> d.getScore() >= threshold)).count();
            long others = results.stream().filter(r -> r.expect() != null).mapToLong(r -> r.found().stream()
                    .filter(d -> d.getScore() >= threshold && !d.getText().contains(r.expect())).count()).sum();
            System.out.printf("EVAL 기준 %.2f | 정답 유지 %d/%d | 문서에 없는 질문인데 근거가 붙음 %d/%d | 정답 질문에 섞인 다른 청크 %d%n",
                    threshold, hits, positives, noisy, negatives, others);
        }
    }
}
