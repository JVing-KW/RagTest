package com.example.ragtest.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.example.ragtest.service.LawReferenceExpander;
import com.example.ragtest.service.LawReferenceVectorStore;
import com.example.ragtest.service.PrecedentSearch;

@Configuration
@EnableConfigurationProperties(RagProperties.class)
public class RagConfig {

    /** 예비 모델(Claude)도 같은 지시문을 쓴다 */
    public static final String SYSTEM_PROMPT = """
            당신은 사용자의 질문에 한국어로 답하는 도우미입니다.
            등록된 문서에서 찾은 참고 자료가 주어지면 그 내용을 우선 근거로 삼아 답하세요.
            참고 자료가 없거나 질문과 관련이 없으면 일반 지식으로 답하되,
            답변 첫 줄에 "(등록된 문서에 없는 내용이라 일반 지식으로 답변합니다)"라고 밝히세요.
            확실하지 않은 내용은 지어내지 말고 모른다고 하세요.
            """;

    // QuestionAnswerAdvisor 기본 템플릿은 "컨텍스트에 없으면 답할 수 없다고 하라"는 규칙이 있어 교체한다.
    // {query}, {question_answer_context} 두 자리표시자는 반드시 있어야 한다.
    public static final String RAG_TEMPLATE = """
            {query}

            아래는 등록된 문서에서 검색한 참고 자료입니다. 비어 있으면 관련 문서가 없다는 뜻입니다.
            ---------------------
            {question_answer_context}
            ---------------------

            참고 자료에 답이 있으면 그 내용을 근거로 답하세요.
            참고 자료가 비어 있거나 질문과 관련이 없으면 일반 지식으로 답하고,
            답변 첫 줄에 "(등록된 문서에 없는 내용이라 일반 지식으로 답변합니다)"라고 적으세요.
            """;

    @Bean
    ChatClient ragChatClient(ChatClient.Builder builder, VectorStore vectorStore, RagProperties properties,
                             LawReferenceExpander lawReferenceExpander, PrecedentSearch precedentSearch,
                             EmbeddingModel embeddingModel) {
        QuestionAnswerAdvisor ragAdvisor = QuestionAnswerAdvisor
                .builder(new LawReferenceVectorStore(vectorStore, lawReferenceExpander, precedentSearch, embeddingModel))
                .searchRequest(SearchRequest.builder()
                        .topK(properties.topK())
                        .similarityThreshold(properties.similarityThreshold())
                        .build())
                .promptTemplate(new PromptTemplate(RAG_TEMPLATE))
                .build();
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(ragAdvisor)
                .build();
    }
}
