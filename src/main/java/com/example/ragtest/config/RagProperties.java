package com.example.ragtest.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "rag")
public record RagProperties(int topK, double similarityThreshold,
                            @DefaultValue("0.34") double keywordSimilarityThreshold, @DefaultValue LawReference lawReference,
                            @DefaultValue Precedent precedent) {

    /** 찾은 법령 조문에 번호로 연결된 조문을 덧붙일지, 최대 몇 개까지 */
    public record LawReference(@DefaultValue("true") boolean enabled, @DefaultValue("3") int maxExtra) {
    }

    /** 판례 검색 (별도 테이블). 기준과 개수는 문서 검색과 따로 둔다. maxPerItems 는 보기(ㄱ, ㄴ, ①, ②)별로 나눠 찾을 때의 전체 최대 */
    public record Precedent(@DefaultValue("true") boolean enabled, @DefaultValue("vector_store_prec") String table,
                            @DefaultValue("0.6") double similarityThreshold, @DefaultValue("2") int maxResults,
                            @DefaultValue("4") int maxPerItems) {
    }
}
