package com.example.ragtest.chat;

import java.time.Instant;
import java.util.List;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 사용자가 한 질문과 답변 기록. 테이블(chat_log)은 ddl-auto=update 로 자동 생성된다.
 * 실패한 요청도 error 에 원인을 남긴다.
 */
@Entity
@Table(name = "chat_log", indexes = @Index(name = "idx_chat_log_created_at", columnList = "created_at"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChatLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, columnDefinition = "text")
    private String question;

    @Column(columnDefinition = "text")
    private String answer;

    /** 참고한 문서 이름 (PostgreSQL text[]) */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(columnDefinition = "text[]")
    private List<String> sources;

    /** 질문부터 답변까지 걸린 시간 */
    @Column(name = "elapsed_ms", nullable = false)
    private long elapsedMs;

    /** 요청한 사용자 IP (nginx 가 넘겨주는 X-Real-IP) */
    @Column(name = "client_ip", length = 45)
    private String clientIp;

    /** 실패했을 때의 에러 메시지. 성공이면 null */
    @Column(columnDefinition = "text")
    private String error;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static ChatLog success(String question, String answer, List<String> sources, long elapsedMs, String clientIp) {
        ChatLog log = new ChatLog();
        log.question = question;
        log.answer = answer;
        log.sources = sources;
        log.elapsedMs = elapsedMs;
        log.clientIp = clientIp;
        return log;
    }

    public static ChatLog failure(String question, String error, long elapsedMs, String clientIp) {
        ChatLog log = new ChatLog();
        log.question = question;
        log.error = error;
        log.elapsedMs = elapsedMs;
        log.clientIp = clientIp;
        return log;
    }
}
