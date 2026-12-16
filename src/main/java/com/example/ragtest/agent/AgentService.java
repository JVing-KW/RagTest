package com.example.ragtest.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.chat.ChatLog;
import com.example.ragtest.chat.ChatLogRepository;
import com.example.ragtest.service.ChatCommand;
import com.example.ragtest.service.RagService;

/**
 * 도구를 쓰는 AI 에이전트 (POST /api/agent).
 *
 * <pre>
 *  ┌─▶ 1. 모델 호출 (대화 + 도구 목록)
 *  │   2. 모델이 도구 호출을 요청했나?  ── 아니오 ─▶ 최종 답변
 *  │        │ 예
 *  │   3. 도구 실행 (ToolCallingManager)
 *  └── 4. 도구 결과를 대화에 붙인다
 *      (maxSteps 번 반복해도 끝나지 않으면 도구 없이 한 번 더 불러 답을 받는다)
 * </pre>
 *
 * Spring AI 의 ChatClient 에 도구를 넘기면 이 반복을 알아서 해 주지만, 여기서는 구조를 보이고
 * 단계마다 기록을 남기고 반복 횟수를 제한하기 위해 직접 반복한다.
 */
@Service
public class AgentService {

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);

    static final String SYSTEM_PROMPT = """
            당신은 등록된 문서를 도구로 찾아보고 한국어로 답하는 AI 에이전트입니다.
            1. 사람, 회사, 프로젝트, 제품, 문서 내용에 관한 질문은 답하기 전에 먼저 searchDocuments 로 검색하세요.
            2. 검색 결과가 질문과 맞지 않으면 검색어를 바꿔 한 번 더 검색하세요.
            3. 어떤 문서가 있는지 물으면 listDocuments, 오늘 날짜나 시각이 필요하면 currentDateTime 을 쓰세요.
            4. 검색 결과에 있는 내용을 근거로 답하고, 답변 끝에 참고한 문서 이름을 적으세요.
            5. 문서에서 찾지 못한 내용은 지어내지 마세요. 일반 지식으로 답할 때는 그렇다고 밝히세요.
            """;
    static final String FINAL_INSTRUCTION =
            "도구 사용 한도에 도달했습니다. 도구를 더 쓰지 말고 지금까지 찾은 내용만으로 답하세요.";

    private static final Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9._:/-]{1,100}");
    private static final int MAX_STEP_RESULT_CHARS = 300;

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager;
    private final AgentTools tools;
    private final ChatLogRepository chatLogRepository;
    private final String defaultModel;
    private final int maxSteps;

    public AgentService(ChatModel chatModel, ToolCallingManager toolCallingManager, AgentTools tools,
                        ChatLogRepository chatLogRepository,
                        @Value("${spring.ai.ollama.chat.options.model}") String defaultModel,
                        @Value("${agent.max-steps:4}") int maxSteps) {
        this.chatModel = chatModel;
        this.toolCallingManager = toolCallingManager;
        this.tools = tools;
        this.chatLogRepository = chatLogRepository;
        this.defaultModel = defaultModel;
        this.maxSteps = Math.max(1, maxSteps);
    }

    public AgentAnswer run(ChatCommand cmd) {
        String model = resolveModel(cmd.model());
        long started = System.currentTimeMillis();
        List<Document> found = Collections.synchronizedList(new ArrayList<>());
        List<AgentStep> steps = new ArrayList<>();
        try {
            ChatOptions withTools = OllamaChatOptions.builder()
                    .model(model)
                    .toolCallbacks(ToolCallbacks.from(tools))
                    .toolContext(AgentTools.FOUND_DOCUMENTS, found)
                    .build();

            List<Message> messages = new ArrayList<>();
            messages.add(new SystemMessage(SYSTEM_PROMPT));
            messages.addAll(RagService.historyMessages(cmd.history()));
            messages.add(new UserMessage(cmd.question()));

            String answer = null;
            for (int round = 1; round <= maxSteps; round++) {
                Prompt prompt = new Prompt(messages, withTools);
                ChatResponse response = chatModel.call(prompt);              // 1. 모델 호출
                AssistantMessage out = output(response);
                if (!out.hasToolCalls()) {                                   // 2. 도구가 필요 없으면 끝
                    answer = out.getText();
                    break;
                }
                ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response); // 3. 도구 실행
                messages = new ArrayList<>(result.conversationHistory());   // 4. 결과를 대화에 붙인다
                steps.addAll(describe(round, out, lastToolResponse(messages)));
            }
            if (answer == null) {
                log.info("에이전트 도구 사용 한도({}) 도달, 도구 없이 답을 받는다", maxSteps);
                messages.add(new UserMessage(FINAL_INSTRUCTION));
                answer = output(chatModel.call(new Prompt(messages, OllamaChatOptions.builder().model(model).build())))
                        .getText();
            }
            answer = answer == null ? "" : answer.strip();

            List<RagService.SourceChunk> sources = distinct(found);
            long ms = elapsed(started);
            save(ChatLog.success("agent:" + model, cmd.question(), answer,
                    sources.stream().map(RagService.SourceChunk::source).distinct().toList(), ms, cmd.clientIp()));
            return new AgentAnswer(answer, steps, sources, model, ms);
        } catch (RuntimeException e) {
            save(ChatLog.failure("agent:" + model, cmd.question(), null,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), elapsed(started), cmd.clientIp()));
            throw e;
        }
    }

    private static AssistantMessage output(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return new AssistantMessage("");
        }
        return response.getResult().getOutput();
    }

    private static ToolResponseMessage lastToolResponse(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof ToolResponseMessage t) {
                return t;
            }
        }
        return null;
    }

    /** 모델이 요청한 도구 호출과 그 결과를 짝지어 기록한다 (화면 표시·디버깅용) */
    private static List<AgentStep> describe(int round, AssistantMessage out, ToolResponseMessage toolResponse) {
        List<ToolResponseMessage.ToolResponse> responses = toolResponse == null ? List.of() : toolResponse.getResponses();
        List<AgentStep> steps = new ArrayList<>();
        List<AssistantMessage.ToolCall> calls = out.getToolCalls();
        for (int i = 0; i < calls.size(); i++) {
            AssistantMessage.ToolCall call = calls.get(i);
            String result = responses.stream()
                    .filter(r -> call.id() != null && !call.id().isBlank() && call.id().equals(r.id()))
                    .map(ToolResponseMessage.ToolResponse::responseData)
                    .findFirst()
                    .orElse(i < responses.size() ? responses.get(i).responseData() : "");
            if (result != null && result.length() > MAX_STEP_RESULT_CHARS) {
                result = result.substring(0, MAX_STEP_RESULT_CHARS) + "…";
            }
            steps.add(new AgentStep(round, call.name(), call.arguments(), result));
        }
        return steps;
    }

    private static List<RagService.SourceChunk> distinct(List<Document> found) {
        Map<String, RagService.SourceChunk> unique = new LinkedHashMap<>();
        synchronized (found) {
            for (Document d : found) {
                RagService.SourceChunk chunk = RagService.SourceChunk.from(d);
                unique.putIfAbsent(chunk.documentId() + "#" + chunk.chunkIndex() + "#" + chunk.source(), chunk);
            }
        }
        return List.copyOf(unique.values());
    }

    private String resolveModel(String requested) {
        if (requested == null || requested.isBlank()) {
            return defaultModel;
        }
        if (!MODEL_NAME.matcher(requested).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "모델 이름이 올바르지 않습니다");
        }
        return requested;
    }

    /** 기록 저장이 실패해도 답변은 그대로 돌려준다. */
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

    /** 도구 호출 한 번: 몇 번째 반복에서, 어떤 도구를, 어떤 인자로 불렀고, 무엇을 돌려받았나 */
    public record AgentStep(int round, String tool, String arguments, String result) {
    }

    public record AgentAnswer(String answer, List<AgentStep> steps, List<RagService.SourceChunk> sources,
                              String model, long elapsedMs) {
    }
}
