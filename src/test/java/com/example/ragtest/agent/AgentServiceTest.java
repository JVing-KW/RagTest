package com.example.ragtest.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import com.example.ragtest.chat.ChatLog;
import com.example.ragtest.chat.ChatLogRepository;
import com.example.ragtest.config.RagProperties;
import com.example.ragtest.service.ChatCommand;
import com.example.ragtest.service.DocumentQueryService;

/** 미리 정해 둔 응답을 돌려주는 가짜 모델로, Ollama·DB 없이 에이전트 반복 구조만 확인한다. */
class AgentServiceTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final ChatLogRepository chatLogRepository = mock(ChatLogRepository.class);
    private final AgentTools tools = new AgentTools(vectorStore, mock(DocumentQueryService.class), new RagProperties(4, 0.4, 0.35, new RagProperties.LawReference(true, 3), null));
    private final ScriptedModel model = new ScriptedModel();

    private AgentService service(int maxSteps) {
        return new AgentService(model, ToolCallingManager.builder().build(), tools, chatLogRepository, "qwen2.5:7b", maxSteps);
    }

    @Test
    void 도구가_필요_없으면_한_번에_답한다() {
        model.reply(text("안녕하세요"));

        AgentService.AgentAnswer answer = service(4).run(command("안녕"));

        assertThat(answer.answer()).isEqualTo("안녕하세요");
        assertThat(answer.steps()).isEmpty();
        assertThat(model.prompts).hasSize(1);
    }

    @Test
    void 모델이_요청한_도구를_실행하고_결과를_대화에_붙여_다시_묻는다() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("c1", "이기우는 PCN 에서 SI 개발을 했다.", Map.of("source", "이력서.txt", "chunk_index", 0))));
        model.reply(toolCall("searchDocuments", "{\"query\":\"이기우 경력\"}"));
        model.reply(text("PCN 에서 SI 개발을 했습니다. (참고: 이력서.txt)"));

        AgentService.AgentAnswer answer = service(4).run(command("이기우 경력 알려줘"));

        assertThat(answer.answer()).contains("PCN");
        assertThat(answer.steps()).singleElement().satisfies(step -> {
            assertThat(step.tool()).isEqualTo("searchDocuments");
            assertThat(step.arguments()).contains("이기우 경력");
            assertThat(step.result()).contains("이력서.txt").contains("SI 개발");
        });
        assertThat(answer.sources()).singleElement().satisfies(s -> assertThat(s.source()).isEqualTo("이력서.txt"));

        // 두 번째 호출에는 모델의 도구 요청과 도구 결과가 대화에 들어 있다
        List<Message> second = model.prompts.get(1).getInstructions();
        assertThat(second).anyMatch(m -> m instanceof AssistantMessage a && a.hasToolCalls());
        assertThat(second).anyMatch(m -> m instanceof ToolResponseMessage);
        verify(chatLogRepository).save(any(ChatLog.class));
    }

    @Test
    void 반복_한도에_닿으면_도구_없이_답을_받는다() {
        model.reply(toolCall("currentDateTime", "{}"));
        model.reply(toolCall("currentDateTime", "{}"));
        model.reply(text("지금까지 찾은 내용으로 답합니다"));

        AgentService.AgentAnswer answer = service(2).run(command("오늘 며칠이야"));

        assertThat(answer.answer()).isEqualTo("지금까지 찾은 내용으로 답합니다");
        assertThat(answer.steps()).hasSize(2).allSatisfy(s -> assertThat(s.result()).contains("한국 시간"));
        Prompt last = model.prompts.getLast();
        assertThat(last.getInstructions().getLast()).isInstanceOf(UserMessage.class)
                .extracting(Message::getText).isEqualTo(AgentService.FINAL_INSTRUCTION);
        assertThat(((ToolCallingChatOptions) last.getOptions()).getToolCallbacks()).isNullOrEmpty();
    }

    // ------------------------------------------------------------------ 도우미

    private static ChatCommand command(String question) {
        return new ChatCommand(question, null, List.of(), "127.0.0.1");
    }

    private static ChatResponse text(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ChatResponse toolCall(String tool, String arguments) {
        AssistantMessage message = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-" + tool, "function", tool, arguments)))
                .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    /** 받은 프롬프트를 기록하고, 정해 둔 응답을 순서대로 돌려주는 가짜 모델 */
    static class ScriptedModel implements ChatModel {
        final List<Prompt> prompts = new ArrayList<>();
        private final Deque<ChatResponse> replies = new ArrayDeque<>();

        void reply(ChatResponse response) {
            replies.add(response);
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return replies.removeFirst();
        }
    }
}
