package com.example.ragtest.llm;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Colab 이 꺼졌을 때, Mac 이 켜져 있으면 Mac 의 Ollama(bge-m3)로 질문을 임베딩해서 같은 벡터 테이블을 검색한다.
 * <p>
 * EC2 는 Mac 에 직접 접속할 수 없으므로, Mac 이 EC2 로 SSH 역방향 터널을 연다
 * ({@code deploy/install-mac-tunnel.sh}: EC2 의 127.0.0.1:11435 → Mac 의 127.0.0.1:11434). 터널은 EC2 안에서만 열려 있다.
 * 문서를 넣을 때와 같은 모델(bge-m3)이라 벡터를 그대로 비교할 수 있다 (ragbatch 도 Mac 의 bge-m3 로 넣는다).
 * <p>
 * Mac(M1, 8GB)은 모델을 메모리에 올리는 데 40~60초 걸리고, 올라온 뒤에는 질문 하나 임베딩에 0.2초 안팎이다.
 * 그래서 질문하는 사람을 기다리게 하지 않도록
 * <ul>
 *   <li>모델이 올라와 있을 때만({@code GET /api/ps}) 벡터 검색을 한다</li>
 *   <li>Mac 은 켜져 있는데 모델이 내려가 있으면, 이번 질문은 키워드 검색으로 넘기고 뒤에서 모델을 올린다</li>
 *   <li>요청마다 keep_alive 를 보내 마지막 사용 뒤 일정 시간(기본 1시간) 모델을 내리지 않게 한다</li>
 * </ul>
 * 주소가 비어 있거나, Mac 이 응답하지 않거나, 검색이 실패하면 빈 값을 돌려주고 호출하는 쪽은 키워드 검색을 쓴다.
 */
@Component
public class MacVectorSearch {

    private static final Logger log = LoggerFactory.getLogger(MacVectorSearch.class);
    private static final Duration CHECK_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration WARM_UP_TIMEOUT = Duration.ofMinutes(3);
    private static final long CACHE_MS = 20_000;

    private final VectorStore vectorStore;
    private final OllamaEmbeddingModel embeddingModel;
    private final URI psUri;
    private final URI embedUri;
    private final Pattern loadedModel;
    private final String warmUpBody;
    // HTTP/1.1 로 고정: 기본값(HTTP/2)은 http:// 주소에 업그레이드를 시도하는데 Ollama 가 이를 늦게 처리해 1~3초 걸린다
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CHECK_TIMEOUT)
            .build();

    private volatile State state = State.UNKNOWN;
    private volatile long checkedAt = 0;
    private final AtomicBoolean warming = new AtomicBoolean(false);

    enum State { UNKNOWN, OFF, LOADING, READY }

    public MacVectorSearch(@Value("${backup.embedding.base-url:}") String baseUrl,
                           @Value("${backup.embedding.keep-alive:1h}") String keepAlive,
                           @Value("${spring.ai.ollama.embedding.options.model}") String model,
                           @Value("${spring.ai.vectorstore.pgvector.table-name}") String table,
                           @Value("${spring.ai.vectorstore.pgvector.dimensions}") int dimensions,
                           JdbcTemplate jdbcTemplate) {
        if (baseUrl == null || baseUrl.isBlank()) {
            this.vectorStore = null;
            this.embeddingModel = null;
            this.psUri = null;
            this.embedUri = null;
            this.loadedModel = null;
            this.warmUpBody = null;
            return;
        }
        String base = baseUrl.replaceAll("/+$", "");
        this.psUri = URI.create(base + "/api/ps");
        this.embedUri = URI.create(base + "/api/embed");
        // /api/ps 의 이름은 "bge-m3:latest" 처럼 태그가 붙는다
        String name = model.contains(":") ? model : model + ":latest";
        this.loadedModel = Pattern.compile("\"name\"\\s*:\\s*\"" + Pattern.quote(name) + "\"");
        this.warmUpBody = "{\"model\":\"%s\",\"input\":\"warm up\",\"keep_alive\":\"%s\"}".formatted(model, keepAlive);

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CHECK_TIMEOUT);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        OllamaApi api = OllamaApi.builder()
                .baseUrl(base)
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .build();
        OllamaEmbeddingModel embedding = OllamaEmbeddingModel.builder()
                .ollamaApi(api)
                .options(OllamaEmbeddingOptions.builder().model(model).keepAlive(keepAlive).build())
                .build();
        this.embeddingModel = embedding;
        // 빈으로 등록하지 않는다 (등록하면 자동 설정된 기본 PgVectorStore 가 만들어지지 않음). 테이블은 이미 있으므로 만들지 않는다
        PgVectorStore store = PgVectorStore.builder(jdbcTemplate, embedding)
                .vectorTableName(table)
                .dimensions(dimensions)
                .distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW)
                .initializeSchema(false)
                .build();
        store.afterPropertiesSet();
        this.vectorStore = store;
        log.info("Mac 벡터 검색 설정됨: {} ({}, keep_alive {})", base, model, keepAlive);
    }

    public boolean isConfigured() {
        return vectorStore != null;
    }

    /** Mac 으로 벡터 검색. 설정이 없거나, Mac 이 꺼져 있거나, 모델이 아직 안 올라왔거나, 실패하면 빈 값 */
    public Optional<List<Document>> search(String query, int topK, double threshold) {
        if (vectorStore == null || state() != State.READY) {
            return Optional.empty();
        }
        try {
            return Optional.of(vectorStore.similaritySearch(SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .similarityThreshold(threshold)
                    .build()));
        } catch (RuntimeException e) {
            log.warn("Mac 벡터 검색 실패 → 키워드 검색: {}", e.getMessage());
            checkedAt = 0;
            return Optional.empty();
        }
    }

    /** Mac 으로 임베딩만 한다 (판례 검색용). 쓸 수 없는 상태면 빈 값 */
    public Optional<List<float[]>> embed(List<String> texts) {
        if (embeddingModel == null || state() != State.READY) {
            return Optional.empty();
        }
        try {
            return Optional.of(embeddingModel.embed(texts));
        } catch (RuntimeException e) {
            log.warn("Mac 임베딩 실패: {}", e.getMessage());
            checkedAt = 0;
            return Optional.empty();
        }
    }

    /** 지금 상태 (20초 동안 기억). 모델이 내려가 있으면 뒤에서 올리기 시작한다 */
    State state() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CACHE_MS) {
            return state;
        }
        State next = check();
        if (next == State.LOADING) {
            warmUp();
        }
        if (next != state) {
            log.info("Mac Ollama 상태: {} → {}", state, next);
        }
        state = next;
        checkedAt = now;
        return next;
    }

    private State check() {
        try {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(psUri).timeout(CHECK_TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return State.OFF;
            }
            return loadedModel.matcher(res.body()).find() ? State.READY : State.LOADING;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return State.OFF;
        }
    }

    /** 모델을 메모리에 올린다 (한 번에 하나만). 끝나면 다음 질문에서 바로 다시 확인한다 */
    private void warmUp() {
        if (!warming.compareAndSet(false, true)) {
            return;
        }
        log.info("Mac Ollama 모델 올리는 중 (이번 질문은 키워드 검색)");
        long started = System.currentTimeMillis();
        http.sendAsync(HttpRequest.newBuilder(embedUri)
                        .timeout(WARM_UP_TIMEOUT)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(warmUpBody))
                        .build(), HttpResponse.BodyHandlers.discarding())
                .whenComplete((res, e) -> {
                    warming.set(false);
                    checkedAt = 0;
                    if (e != null) {
                        log.warn("Mac Ollama 모델 올리기 실패: {}", e.getMessage());
                    } else {
                        log.info("Mac Ollama 모델 올림: HTTP {} ({}ms)", res.statusCode(), System.currentTimeMillis() - started);
                    }
                });
    }
}
