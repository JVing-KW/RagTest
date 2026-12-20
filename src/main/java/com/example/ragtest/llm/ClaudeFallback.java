package com.example.ragtest.llm;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaRawMessageStreamEvent;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;

import jakarta.annotation.PreDestroy;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/**
 * Colab(Ollama)이 꺼져 있을 때 답변에 쓰는 예비 모델 (Claude API).
 * <p>
 * Claude API 는 사용한 만큼 요금이 나가므로, 공개 사이트에서 비용이 불어나지 않도록
 * IP 당 하루 사용 횟수와 전체 하루 사용 횟수를 제한한다 (한국 시간 자정에 초기화, 서버 재시작 시에도 초기화).
 * API 키가 없으면 꺼진다.
 */
@Component
public class ClaudeFallback {

    static final String REFUSAL_NOTICE = "\n\n(예비 모델이 이 요청에는 답하지 않았습니다.)";
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final AnthropicClient client;
    private final String model;
    private final long maxTokens;
    private final BetaOutputConfig.Effort effort;
    private final int perIpDailyLimit;
    private final int totalDailyLimit;

    private final Map<String, Integer> usedByIp = new HashMap<>();
    private LocalDate usageDay = LocalDate.now(KST);
    private int usedTotal = 0;

    public ClaudeFallback(@Value("${fallback.claude.api-key:}") String apiKey,
                          @Value("${fallback.claude.model:claude-opus-5-5}") String model,
                          @Value("${fallback.claude.max-tokens:4096}") long maxTokens,
                          @Value("${fallback.claude.effort:medium}") String effort,
                          @Value("${fallback.claude.daily-limit-per-ip:20}") int perIpDailyLimit,
                          @Value("${fallback.claude.daily-limit-total:200}") int totalDailyLimit) {
        this.client = apiKey == null || apiKey.isBlank() ? null
                : AnthropicOkHttpClient.builder().apiKey(apiKey.strip()).build();
        this.model = model;
        this.maxTokens = maxTokens;
        this.effort = BetaOutputConfig.Effort.of(effort);
        this.perIpDailyLimit = perIpDailyLimit;
        this.totalDailyLimit = totalDailyLimit;
    }

    public boolean isEnabled() {
        return client != null;
    }

    public String model() {
        return model;
    }

    /** 이번 요청에 예비 모델을 써도 되는지 확인하고, 되면 사용 횟수를 1 올린다 */
    public synchronized boolean tryAcquire(String clientIp) {
        LocalDate today = LocalDate.now(KST);
        if (!today.equals(usageDay)) {
            usageDay = today;
            usedByIp.clear();
            usedTotal = 0;
        }
        String ip = clientIp == null ? "unknown" : clientIp;
        int used = usedByIp.getOrDefault(ip, 0);
        if (usedTotal >= totalDailyLimit || used >= perIpDailyLimit) {
            return false;
        }
        usedByIp.put(ip, used + 1);
        usedTotal++;
        return true;
    }

    /**
     * 답변을 글자가 생성되는 대로 돌려준다.
     *
     * @param system  시스템 프롬프트
     * @param history 이전 대화 (role 은 "user" / "assistant", 오래된 것부터)
     * @param user    이번 사용자 메시지 (검색한 참고 자료 포함)
     */
    public Flux<String> stream(String system, List<Turn> history, String user) {
        if (client == null) {
            return Flux.error(new IllegalStateException("예비 모델 API 키가 설정되지 않았습니다"));
        }
        MessageCreateParams.Builder builder = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .system(system)
                .outputConfig(BetaOutputConfig.builder().effort(effort).build())
                // 안전 분류기가 거절하면 서버가 다른 모델로 다시 시도한다
                .fallbacksDefault()
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
        for (Turn turn : alternate(history, user)) {
            if ("assistant".equals(turn.role())) {
                builder.addAssistantMessage(turn.content());
            } else {
                builder.addUserMessage(turn.content());
            }
        }
        MessageCreateParams params = builder.build();

        return Flux.using(
                        () -> client.beta().messages().createStreaming(params),
                        (StreamResponse<BetaRawMessageStreamEvent> response) -> Flux.fromStream(response.stream())
                                .concatMap(ClaudeFallback::textOf),
                        StreamResponse::close)
                .subscribeOn(Schedulers.boundedElastic());
    }

    private static Flux<String> textOf(BetaRawMessageStreamEvent event) {
        var text = event.contentBlockDelta().flatMap(d -> d.delta().text());
        if (text.isPresent()) {
            return Flux.just(text.get().text());
        }
        boolean refused = event.messageDelta()
                .flatMap(d -> d.delta().stopReason())
                .filter(BetaStopReason.REFUSAL::equals)
                .isPresent();
        return refused ? Flux.just(REFUSAL_NOTICE) : Flux.empty();
    }

    /**
     * Messages API 는 user 로 시작해서 user / assistant 가 번갈아 와야 한다.
     * 빈 턴은 빼고, 같은 역할이 이어지면 합치고, 앞쪽 assistant 는 버린 뒤 이번 질문을 마지막 user 로 붙인다.
     */
    static List<Turn> alternate(List<Turn> history, String user) {
        List<Turn> result = new ArrayList<>();
        List<Turn> all = new ArrayList<>(history == null ? List.of() : history);
        all.add(new Turn("user", user));
        for (Turn turn : all) {
            if (turn == null || turn.content() == null || turn.content().isBlank()) {
                continue;
            }
            String role = "assistant".equals(turn.role()) ? "assistant" : "user";
            if (result.isEmpty() && role.equals("assistant")) {
                continue;
            }
            if (!result.isEmpty() && result.getLast().role().equals(role)) {
                Turn last = result.removeLast();
                result.add(new Turn(role, last.content() + "\n\n" + turn.content()));
            } else {
                result.add(new Turn(role, turn.content()));
            }
        }
        return result;
    }

    @PreDestroy
    void close() {
        if (client != null) {
            client.close();
        }
    }

    public record Turn(String role, String content) {
    }
}
