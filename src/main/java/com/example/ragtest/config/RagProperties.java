package com.example.ragtest.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "rag")
public record RagProperties(int topK, double similarityThreshold,
                            @DefaultValue("0.34") double keywordSimilarityThreshold, @DefaultValue LawReference lawReference) {

    /** 찾은 법령 조문에 번호로 연결된 조문을 덧붙일지, 최대 몇 개까지 */
    public record LawReference(@DefaultValue("true") boolean enabled, @DefaultValue("3") int maxExtra) {
    }
}
