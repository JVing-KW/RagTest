package com.example.ragtest.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.chat.ChatLog;
import com.example.ragtest.chat.ChatLogRepository;
import com.example.ragtest.config.RagConfig;
import com.example.ragtest.config.RagProperties;
import com.example.ragtest.llm.ClaudeFallback;
import com.example.ragtest.llm.MacVectorSearch;
import com.example.ragtest.llm.OllamaHealth;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    /** 이전 대화는 최근 것만 보낸다 (작은 모델의 컨텍스트와 응답 속도를 고려) */
    private static final int MAX_HISTORY_TURNS = 10;
    private static final int MAX_TURN_CHARS = 4000;
    private static final Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9._:/-]{1,100}");
    private static final Pattern THINK_BLOCK = Pattern.compile("(?s)<think>.*?</think>");

    private final ChatClient ragChatClient;
    private final ChatLogRepository chatLogRepository;
    private final String defaultModel;
    private final OllamaHealth ollamaHealth;
    private final ClaudeFallback claude;
    private final DocumentQueryService documentQueryService;
    private final RagProperties ragProperties;
    private final MacVectorSearch macVectorSearch;
    private final LawReferenceExpander lawReferenceExpander;
    private final PrecedentSearch precedentSearch;

    public RagService(ChatClient ragChatClient, ChatLogRepository chatLogRepository,
                      @Value("${spring.ai.ollama.chat.options.model}") String defaultModel,
                      OllamaHealth ollamaHealth, ClaudeFallback claude,
                      DocumentQueryService documentQueryService, RagProperties ragProperties,
                      MacVectorSearch macVectorSearch, LawReferenceExpander lawReferenceExpander,
                      PrecedentSearch precedentSearch) {
        this.ragChatClient = ragChatClient;
        this.chatLogRepository = chatLogRepository;
        this.defaultModel = defaultModel;
        this.ollamaHealth = ollamaHealth;
        this.claude = claude;
        this.documentQueryService = documentQueryService;
        this.ragProperties = ragProperties;
        this.macVectorSearch = macVectorSearch;
        this.lawReferenceExpander = lawReferenceExpander;
        this.precedentSearch = precedentSearch;
    }

    /** Colab(Ollama)이 꺼져 있고 예비 모델이 설정돼 있으면 예비 경로로 답한다 */
    private boolean useFallback() {
        return claude.isEnabled() && !ollamaHealth.isUp();
    }

    // ------------------------------------------------------------------ 한 번에 응답 (POST /api/chat)

    /** 질문에 답하고, 성공이든 실패든 chat_log 에 기록한다. */
    public Answer ask(ChatCommand cmd) {
        if (useFallback()) {
            return askFallback(cmd);
        }
        String model = resolveModel(cmd.model());
        long started = System.currentTimeMillis();
        try {
            ChatClientResponse response = prompt(cmd, model).call().chatClientResponse();
            String answer = response.chatResponse() == null ? ""
                    : response.chatResponse().getResult().getOutput().getText();
            List<String> sources = sourceNames(retrievedDocuments(response));
            save(ChatLog.success(model, cmd.question(), answer, sources, elapsed(started), cmd.clientIp()));
            return new Answer(answer, sources);
        } catch (RuntimeException e) {
            save(ChatLog.failure(model, cmd.question(), null, describe(e), elapsed(started), cmd.clientIp()));
            throw e;
        }
    }

    // ------------------------------------------------------------------ 스트리밍 (POST /api/chat/stream)

    /**
     * 답변을 글자가 생성되는 대로 SSE 로 보낸다. 이벤트 종류:
     * <ul>
     *   <li>{@code meta}     {model}</li>
     *   <li>{@code sources}  검색된 청크 목록 (한 번)</li>
     *   <li>{@code thinking} 모델의 생각 과정 조각 (thinking 모델일 때)</li>
     *   <li>{@code delta}    답변 조각</li>
     *   <li>{@code done}     {elapsedMs}</li>
     *   <li>{@code error}    {message}</li>
     * </ul>
     * 사용자가 중지하면(연결 끊김) 받은 데까지를 "중지됨"으로 기록한다.
     */
    public Flux<ServerSentEvent<Object>> stream(ChatCommand cmd) {
        if (useFallback()) {
            return streamFallback(cmd);
        }
        String model = resolveModel(cmd.model());
        long started = System.currentTimeMillis();
        StringBuilder answer = new StringBuilder();
        List<SourceChunk> sources = new ArrayList<>();
        AtomicBoolean sourcesSent = new AtomicBoolean(false);
        AtomicBoolean recorded = new AtomicBoolean(false);

        Flux<ServerSentEvent<Object>> body = prompt(cmd, model).stream().chatClientResponse()
                .concatMap(response -> {
                    List<ServerSentEvent<Object>> events = new ArrayList<>(2);
                    if (!sourcesSent.get()) {
                        List<Document> docs = retrievedDocuments(response);
                        if (docs != null) {
                            sourcesSent.set(true);
                            docs.stream().map(SourceChunk::from).forEach(sources::add);
                            events.add(event("sources", sources));
                        }
                    }
                    if (response.chatResponse() != null && response.chatResponse().getResult() != null) {
                        AssistantMessage out = response.chatResponse().getResult().getOutput();
                        Object thinking = out.getMetadata().get("thinking");
                        if (thinking instanceof String t && !t.isEmpty()) {
                            events.add(event("thinking", Map.of("text", t)));
                        }
                        String text = out.getText();
                        if (text != null && !text.isEmpty()) {
                            answer.append(text);
                            events.add(event("delta", Map.of("text", text)));
                        }
                    }
                    return Flux.fromIterable(events);
                })
                .concatWith(Mono.defer(() -> {
                    long ms = elapsed(started);
                    return record(recorded, ChatLog.success(model, cmd.question(), answer.toString(),
                            sourceNamesOf(sources), ms, cmd.clientIp()))
                            .thenReturn(event("done", Map.of("elapsedMs", ms)));
                }))
                .onErrorResume(e -> {
                    log.warn("스트리밍 답변 실패: {}", describe(e));
                    return record(recorded, ChatLog.failure(model, cmd.question(), answer.toString(), describe(e),
                            elapsed(started), cmd.clientIp()))
                            .thenReturn(event("error", Map.of("message", describe(e))));
                })
                .doOnCancel(() -> record(recorded, ChatLog.failure(model, cmd.question(), answer.toString(),
                        "사용자가 중지함", elapsed(started), cmd.clientIp())).subscribe());

        return Flux.concat(Flux.just(event("meta", Map.of("model", model))), body);
    }

    // ------------------------------------------------------------------ 예비 경로 (Colab 꺼짐 → Mac 벡터 검색 또는 키워드 검색 + Claude)

    /**
     * Colab 이 꺼지면 답변은 Claude 가 만든다. 문서는 Mac 이 켜져 있으면 Mac 의 bge-m3 로 벡터 검색하고,
     * 아니면 키워드로 찾는다 (fallbackDocuments).
     * 이벤트 형식은 일반 스트리밍과 같다 (meta 의 model 에 예비 모델 이름이 들어간다).
     */
    private Flux<ServerSentEvent<Object>> streamFallback(ChatCommand cmd) {
        String model = fallbackModelName();
        long started = System.currentTimeMillis();
        if (!claude.tryAcquire(cmd.clientIp())) {
            save(ChatLog.failure(model, cmd.question(), null, "예비 모델 하루 사용 한도 초과", 0, cmd.clientIp()));
            return Flux.just(event("meta", Map.of("model", model)),
                    event("error", Map.of("message", FALLBACK_LIMIT_MESSAGE)));
        }
        List<Document> docs = fallbackDocuments(cmd);
        List<SourceChunk> sources = docs.stream().map(SourceChunk::from).toList();
        StringBuilder answer = new StringBuilder();
        AtomicBoolean recorded = new AtomicBoolean(false);

        Flux<ServerSentEvent<Object>> body = claude
                .stream(RagConfig.SYSTEM_PROMPT, fallbackHistory(cmd.history()), fallbackPrompt(cmd, docs))
                .map(text -> {
                    answer.append(text);
                    return event("delta", Map.of("text", text));
                })
                .concatWith(Mono.defer(() -> {
                    long ms = elapsed(started);
                    return record(recorded, ChatLog.success(model, cmd.question(), answer.toString(),
                            sourceNamesOf(sources), ms, cmd.clientIp()))
                            .thenReturn(event("done", Map.of("elapsedMs", ms)));
                }))
                .onErrorResume(e -> {
                    log.warn("예비 모델 답변 실패: {}", describe(e));
                    return record(recorded, ChatLog.failure(model, cmd.question(), answer.toString(), describe(e),
                            elapsed(started), cmd.clientIp()))
                            .thenReturn(event("error", Map.of("message", "예비 모델 답변에 실패했습니다")));
                })
                .doOnCancel(() -> record(recorded, ChatLog.failure(model, cmd.question(), answer.toString(),
                        "사용자가 중지함", elapsed(started), cmd.clientIp())).subscribe());

        return Flux.concat(Flux.just(event("meta", Map.of("model", model)), event("sources", sources)), body);
    }

    private Answer askFallback(ChatCommand cmd) {
        String model = fallbackModelName();
        long started = System.currentTimeMillis();
        if (!claude.tryAcquire(cmd.clientIp())) {
            save(ChatLog.failure(model, cmd.question(), null, "예비 모델 하루 사용 한도 초과", 0, cmd.clientIp()));
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, FALLBACK_LIMIT_MESSAGE);
        }
        List<Document> docs = fallbackDocuments(cmd);
        List<String> sources = sourceNames(docs);
        try {
            String answer = String.join("", claude
                    .stream(RagConfig.SYSTEM_PROMPT, fallbackHistory(cmd.history()), fallbackPrompt(cmd, docs))
                    .collectList().block());
            save(ChatLog.success(model, cmd.question(), answer, sources, elapsed(started), cmd.clientIp()));
            return new Answer(answer, sources);
        } catch (RuntimeException e) {
            save(ChatLog.failure(model, cmd.question(), null, describe(e), elapsed(started), cmd.clientIp()));
            throw e;
        }
    }

    private static final String FALLBACK_LIMIT_MESSAGE =
            "지금은 답변 서버(Colab)가 꺼져 있고, 예비 모델의 오늘 사용 한도를 모두 썼습니다. 나중에 다시 시도해 주세요.";

    private String fallbackModelName() {
        return claude.model() + " (예비)";
    }

    /**
     * 예비 경로의 문서 검색.
     * <ol>
     *   <li>Mac 이 켜져 있으면 Mac 의 bge-m3 로 벡터 검색 (Colab 경로와 같은 질문 문장, 같은 top-k·임계값)</li>
     *   <li>아니면 키워드 검색 (keywordDocuments)</li>
     * </ol>
     * 찾은 법령 조문에는 번호로 연결된 조문을 덧붙인다 (Colab 경로는 RagConfig 의 LawReferenceVectorStore 가 한다).
     * 판례는 벡터로만 찾으므로 Mac 이 꺼져 있으면 붙지 않는다.
     */
    private List<Document> fallbackDocuments(ChatCommand cmd) {
        String question = withPreviousQuestion(cmd);
        List<Document> found = lawReferenceExpander.expand(question, searchFallback(cmd));
        return precedentSearch.append(question, found, macVectorSearch::embed);
    }

    private List<Document> searchFallback(ChatCommand cmd) {
        java.util.Optional<List<Document>> vector = macVectorSearch.search(
                withPreviousQuestion(cmd), ragProperties.topK(), ragProperties.similarityThreshold());
        if (vector.isPresent()) {
            log.info("예비 경로 문서 검색: Mac 벡터 검색 {}건", vector.get().size());
            return vector.get();
        }
        List<Document> docs = keywordDocuments(cmd);
        log.info("예비 경로 문서 검색: 키워드 검색 {}건", docs.size());
        return docs;
    }

    /**
     * 키워드 검색. 직전 질문은 "(직전 질문: …)" 글자째 붙이지 않고 따로 넘겨서, 이번 질문 낱말을 밀어내지 않고
     * 낮은 점수로만 보탠다 (DocumentQueryService.keywordSearch 참고).
     * 관련도가 rag.keyword-similarity-threshold 보다 낮은 청크는 근거와 출처에서 뺀다.
     */
    private List<Document> keywordDocuments(ChatCommand cmd) {
        try {
            return documentQueryService.keywordSearch(cmd.question(), previousQuestion(cmd), ragProperties.topK())
                    .stream()
                    .filter(d -> d.getScore() == null || d.getScore() >= ragProperties.keywordSimilarityThreshold())
                    .toList();
        } catch (RuntimeException e) {
            log.warn("키워드 검색 실패: {}", e.getMessage());
            return List.of();
        }
    }

    /** RAG 템플릿에 질문과 검색한 청크를 채운다 (QuestionAnswerAdvisor 가 하는 일을 직접) */
    private static String fallbackPrompt(ChatCommand cmd, List<Document> docs) {
        String context = docs.stream()
                .map(d -> "[문서: " + d.getMetadata().getOrDefault("source", "unknown") + "]\n" + d.getText())
                .collect(java.util.stream.Collectors.joining("\n\n"));
        return RagConfig.RAG_TEMPLATE
                .replace("{query}", cmd.question())
                .replace("{question_answer_context}", context);
    }

    private static List<ClaudeFallback.Turn> fallbackHistory(List<ChatCommand.Turn> history) {
        return historyMessages(history).stream()
                .map(m -> new ClaudeFallback.Turn(m instanceof AssistantMessage ? "assistant" : "user", m.getText()))
                .toList();
    }

    // ------------------------------------------------------------------ 공통

    private ChatClient.ChatClientRequestSpec prompt(ChatCommand cmd, String model) {
        return ragChatClient.prompt()
                .options(OllamaChatOptions.builder().model(model))
                .messages(historyMessages(cmd.history()))
                .user(withPreviousQuestion(cmd));
    }

    /**
     * QuestionAnswerAdvisor 는 이번 사용자 메시지만으로 문서를 검색한다.
     * "그 회사 대표는?"처럼 앞 질문을 가리키는 후속 질문도 맞는 문서를 찾도록 직전 질문을 함께 붙인다.
     */
    private static String withPreviousQuestion(ChatCommand cmd) {
        String previous = previousQuestion(cmd);
        return previous == null ? cmd.question() : cmd.question() + "\n\n(직전 질문: " + previous + ")";
    }

    /** 대화에서 가장 최근 사용자 질문 (앞 300자), 없으면 null */
    static String previousQuestion(ChatCommand cmd) {
        List<ChatCommand.Turn> history = cmd.history();
        for (int i = history.size() - 1; i >= 0; i--) {
            ChatCommand.Turn turn = history.get(i);
            if (turn != null && "user".equals(turn.role()) && turn.content() != null && !turn.content().isBlank()) {
                String previous = turn.content().strip();
                return previous.length() > 300 ? previous.substring(0, 300) : previous;
            }
        }
        return null;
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

    /** 화면이 보낸 이전 대화를 모델 메시지로 바꾼다. 최근 턴만, <think> 는 빼고. 에이전트도 같이 쓴다. */
    public static List<Message> historyMessages(List<ChatCommand.Turn> history) {
        List<ChatCommand.Turn> recent = history.subList(Math.max(0, history.size() - MAX_HISTORY_TURNS), history.size());
        List<Message> messages = new ArrayList<>();
        for (ChatCommand.Turn turn : recent) {
            if (turn == null || turn.content() == null || turn.content().isBlank()) {
                continue;
            }
            String content = THINK_BLOCK.matcher(turn.content()).replaceAll("").strip();
            if (content.length() > MAX_TURN_CHARS) {
                content = content.substring(0, MAX_TURN_CHARS);
            }
            if ("assistant".equals(turn.role())) {
                messages.add(new AssistantMessage(content));
            } else if ("user".equals(turn.role())) {
                messages.add(new UserMessage(content));
            }
        }
        return messages;
    }

    @SuppressWarnings("unchecked")
    private static List<Document> retrievedDocuments(ChatClientResponse response) {
        return (List<Document>) response.context().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
    }

    private static List<String> sourceNames(List<Document> docs) {
        if (docs == null) {
            return List.of();
        }
        return docs.stream()
                .map(d -> String.valueOf(d.getMetadata().getOrDefault("source", "unknown")))
                .distinct()
                .toList();
    }

    private static List<String> sourceNamesOf(List<SourceChunk> chunks) {
        return chunks.stream().map(SourceChunk::source).distinct().toList();
    }

    /** 한 요청은 한 번만 기록한다 (완료·실패·중지 중 먼저 온 것). DB 저장은 별도 스레드에서. */
    private Mono<Void> record(AtomicBoolean recorded, ChatLog chatLog) {
        if (!recorded.compareAndSet(false, true)) {
            return Mono.empty();
        }
        return Mono.fromRunnable(() -> save(chatLog)).subscribeOn(Schedulers.boundedElastic()).then();
    }

    /** 기록 저장이 실패해도 사용자 답변은 그대로 돌려준다. */
    private void save(ChatLog chatLog) {
        try {
            chatLogRepository.save(chatLog);
        } catch (RuntimeException e) {
            log.warn("chat_log 저장 실패: {}", e.getMessage());
        }
    }

    private static ServerSentEvent<Object> event(String name, Object data) {
        return ServerSentEvent.builder(data).event(name).build();
    }

    private static String describe(Throwable e) {
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    private static long elapsed(long started) {
        return System.currentTimeMillis() - started;
    }

    public record Answer(String answer, List<String> sources) {
    }

    /** 화면의 출처 표시에 쓰는 검색 청크. relatedTo 는 관련 조문으로 덧붙인 청크에만 있다 (연결된 조문, 예: 제250조) */
    public record SourceChunk(String source, String documentId, Integer chunkIndex, Double score, String content,
                              String relatedTo, boolean precedent) {

        public static SourceChunk from(Document d) {
            Map<String, Object> m = d.getMetadata();
            Object index = m.get("chunk_index");
            String text = d.getText() == null ? "" : d.getText();
            return new SourceChunk(
                    String.valueOf(m.getOrDefault("source", "unknown")),
                    m.get("parent_document_id") == null ? null : String.valueOf(m.get("parent_document_id")),
                    index instanceof Number n ? n.intValue() : null,
                    d.getScore(),
                    text.length() > 800 ? text.substring(0, 800) + "…" : text,
                    (String) m.get(LawReferenceExpander.RELATED_TO),
                    PrecedentSearch.DOC_TYPE.equals(m.get("doc_type")));
        }
    }
}
