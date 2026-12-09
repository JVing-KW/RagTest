package com.example.ragtest.service;

import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RagService {

    private final ChatClient ragChatClient;

    public Answer ask(String question) {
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

    public record Answer(String answer, List<String> sources) {
    }
}
