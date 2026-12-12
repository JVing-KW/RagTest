package com.example.ragtest.service;

import java.util.List;

/**
 * 질문 요청.
 *
 * @param question 이번 질문
 * @param model    답변 모델. 비어 있으면 기본 모델(OLLAMA_CHAT_MODEL)
 * @param history  이전 대화 (오래된 것부터). 화면이 대화를 이어가기 위해 보낸다
 * @param clientIp 사용자 IP (기록용)
 */
public record ChatCommand(String question, String model, List<Turn> history, String clientIp) {

    public ChatCommand {
        history = history == null ? List.of() : history;
    }

    /** 이전 대화 한 턴. role 은 "user" 또는 "assistant" */
    public record Turn(String role, String content) {
    }
}
