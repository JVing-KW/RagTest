package com.example.ragtest.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(RagProperties.class)
public class RagConfig {

    private static final String SYSTEM_PROMPT = """
            당신은 주어진 문서를 근거로 질문에 답하는 도우미입니다.
            제공된 컨텍스트에 있는 내용만 사용해 한국어로 답하세요.
            컨텍스트에서 답을 찾을 수 없으면 모른다고 답하세요.
            """;

    @Bean
    ChatClient ragChatClient(ChatClient.Builder builder, VectorStore vectorStore, RagProperties properties) {
        QuestionAnswerAdvisor ragAdvisor = QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder()
                        .topK(properties.topK())
                        .similarityThreshold(properties.similarityThreshold())
                        .build())
                .build();
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(ragAdvisor)
                .build();
    }
}
