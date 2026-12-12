package com.example.ragtest.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import com.example.ragtest.chat.ChatLog;
import com.example.ragtest.chat.ChatLogRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private final ChatClient ragChatClient;
    private final ChatLogRepository chatLogRepository;

    /** 질문에 답하고, 성공이든 실패든 chat_log 에 기록한다. */
    public Answer ask(String question, String clientIp) {
        long started = System.currentTimeMillis();
        try {
            Answer answer = generate(question);
            save(ChatLog.success(question, answer.answer(), answer.sources(), elapsed(started), clientIp));
            return answer;
        } catch (RuntimeException e) {
            save(ChatLog.failure(question, e.getClass().getSimpleName() + ": " + e.getMessage(), elapsed(started), clientIp));
            throw e;
        }
    }

    private Answer generate(String question) {
        ChatClientResponse response = ragChatClient.prompt()
                .user(question)
                .call()
                .chatClientResponse();

        String answer = response.chatResponse() == null ? ""
                : response.chatResponse().getResult().getOutput().getText();

        @SuppressWarnings("unchecked")
        List<Document> docs = (List<Document>) response.context()
                .getOrDefault(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, List.of());
        List<String> sources = docs.stream()
                .map(d -> String.valueOf(d.getMetadata().getOrDefault("source", "unknown")))
                .distinct()
                .toList();

        return new Answer(answer, sources);
    }

    /** 기록 저장이 실패해도 사용자 답변은 그대로 돌려준다. */
    private void save(ChatLog chatLog) {
        try {
            chatLogRepository.save(chatLog);
        } catch (RuntimeException e) {
            log.warn("chat_log 저장 실패: {}", e.getMessage());
        }
    }

    private static long elapsed(long started) {
        return System.currentTimeMillis() - started;
    }

    public record Answer(String answer, List<String> sources) {
    }
}
