package com.example.ragtest.llm;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Colab 의 Ollama 가 지금 응답하는지 확인한다 (GET /api/tags, 3초 제한).
 * 질문마다 확인하면 느려지므로 결과를 20초 동안 기억한다.
 */
@Component
public class OllamaHealth {

    private static final Logger log = LoggerFactory.getLogger(OllamaHealth.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final long CACHE_MS = 20_000;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI tagsUri;

    private volatile boolean up = true;
    private volatile long checkedAt = 0;

    public OllamaHealth(@Value("${spring.ai.ollama.base-url}") String baseUrl) {
        this.tagsUri = URI.create(baseUrl.replaceAll("/+$", "") + "/api/tags");
    }

    public boolean isUp() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CACHE_MS) {
            return up;
        }
        boolean result = check();
        if (result != up) {
            log.info("Ollama 상태 변경: {}", result ? "응답함" : "응답 없음 → 예비 모델 사용");
        }
        up = result;
        checkedAt = now;
        return result;
    }

    /** 상태가 바뀐 것을 알았을 때 (예: 호출 실패) 다음 질문에서 바로 다시 확인하게 한다 */
    public void invalidate() {
        checkedAt = 0;
    }

    private boolean check() {
        try {
            HttpRequest request = HttpRequest.newBuilder(tagsUri)
                    .timeout(TIMEOUT)
                    .header("ngrok-skip-browser-warning", "1")
                    .GET()
                    .build();
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode() == 200;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }
}
