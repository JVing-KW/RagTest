# RAG 설정 정리

RagTest의 RAG 관련 설정, 파일 위치, 사용 라이브러리를 한곳에 정리한 문서입니다.
(기준: 커밋 `25bb08d`, Spring Boot 4.2.0 + Spring AI 2.1.0)

---

## 1. 전체 구조

```
[Vue 프론트엔드]  ──HTTP──▶  [Spring Boot 백엔드]  ──ngrok──▶  [Colab Ollama]
  frontend/                    src/main/java/...                 qwen2.5:7b (답변)
                                     │                           bge-m3 (임베딩)
                                     ▼
                              [AWS RDS PostgreSQL + pgvector]
                                vector_store_bge_m3 테이블 (1024차원)
```

**문서 등록 흐름**: 텍스트 → `TokenTextSplitter`로 청크 분할 → Ollama `bge-m3`로 임베딩 → pgvector `vector_store_bge_m3`에 저장

**질문 흐름**: 질문 → 임베딩 → pgvector에서 유사 청크 검색(top-k, 유사도 임계값) → `QuestionAnswerAdvisor`가 프롬프트에 참고 자료 삽입 → `qwen2.5:7b`가 답변 생성 → 답변 + 출처(source) 반환

---

## 2. 파일 위치

```
RagTest/
├── build.gradle                         # 의존성 (Spring AI BOM, Ollama/pgvector 스타터)
├── .env.example                         # 환경 변수 예시 → 복사해서 .env 로 사용 (git 제외)
├── src/main/resources/
│   └── application.properties           # DB / pgvector / Ollama / RAG / CORS 설정
├── src/main/java/com/example/ragtest/
│   ├── config/
│   │   ├── RagConfig.java               # ChatClient + QuestionAnswerAdvisor + 프롬프트 템플릿
│   │   ├── RagProperties.java           # rag.top-k, rag.similarity-threshold 바인딩
│   │   ├── CorsConfig.java              # 프론트엔드 도메인 허용 (/api/**)
│   │   └── AdminAuth.java               # X-Admin-Token 확인 (질문 기록 조회, 문서 삭제·교체, 큰 문서 등록)
│   ├── service/
│   │   ├── DocumentIngestionService.java  # 청크 분할 + 벡터 저장 (문서 등록, 이름 NFC 정규화)
│   │   ├── DocumentQueryService.java      # 문서 목록·청크 조회·삭제 (JdbcTemplate)
│   │   ├── ChatCommand.java               # 질문 + 모델 + 이전 대화
│   │   └── RagService.java                # 질문 → 답변(일반/스트리밍) + 출처, chat_log 저장
│   ├── chat/
│   │   ├── ChatLog.java                 # 질문 기록 엔티티 (chat_log 테이블)
│   │   └── ChatLogRepository.java
│   └── controller/
│       ├── RagController.java           # 질문 (/api/chat, /api/chat/stream)
│       ├── DocumentController.java      # 문서 (/api/documents)
│       ├── ModelController.java         # 모델 목록 (/api/models)
│       └── ChatLogController.java       # 질문 기록 조회 (/api/chats, 관리자 토큰 필요)
├── colab/
│   └── ollama_server.ipynb              # Colab에서 Ollama + ngrok 띄우는 노트북
├── frontend/
│   ├── .env.example                     # VITE_API_BASE_URL (배포 시 백엔드 주소)
│   └── src/
│       ├── api.js                       # 백엔드 호출, SSE 스트림 파싱, <think> 분리
│       ├── router.js                    # / , /c/:id(대화), /knowledge(지식), /admin/logs(질문 기록)
│       ├── utils.js                     # 복사(HTTP 환경 대비), 토스트, 날짜 형식
│       ├── stores/
│       │   ├── chats.js                 # 대화 목록 (브라우저 localStorage), 진행 중인 답변
│       │   └── settings.js              # 테마, 모델, 관리자 토큰, 생각 과정 표시
│       ├── views/
│       │   ├── ChatView.vue             # 시작 화면 + 대화 (스트리밍, 중지, 다시 생성, 수정)
│       │   ├── KnowledgeView.vue        # 문서 목록·업로드·청크 보기·삭제
│       │   └── AdminLogsView.vue        # 서버 질문 기록 (관리자)
│       └── components/
│           ├── Sidebar.vue              # 새 채팅, 검색, 날짜별 대화 목록, 고정·이름 바꾸기·삭제
│           ├── ModelSelector.vue        # 상단 모델 선택
│           ├── ChatMessage.vue          # 메시지 (마크다운, 생각 과정, 출처, 복사)
│           ├── MessageInput.vue         # 입력창 (+ 문서 바로 등록)
│           ├── Markdown.vue             # marked + DOMPurify
│           ├── SettingsModal.vue        # 설정 (일반, 대화, 관리자)
│           └── Icon.vue                 # 인라인 SVG 아이콘
└── docs/
    ├── colab-ollama.md                  # Colab Ollama 실행 가이드
    ├── work-log.md                      # 작업 기록
    └── rag-config.md                    # (이 문서)
```

---

## 3. 라이브러리 (`build.gradle`)

```groovy
ext {
    // Spring AI 버전. 아래 BOM이 Spring AI 모듈들의 버전을 이 값으로 맞춰 준다.
    set('springAiVersion', '2.1.0')
}

dependencies {
    // JPA + PostgreSQL 데이터소스 자동 설정. pgvector 저장소가 이 DataSource(JdbcTemplate)를 사용한다.
    implementation 'org.springframework.boot:spring-boot-starter-data-jpa'

    // RestClient. Spring AI의 Ollama 클라이언트가 HTTP 호출에 사용한다.
    implementation 'org.springframework.boot:spring-boot-starter-restclient'

    // REST API(/api/chat, /api/documents) 제공용 웹 MVC
    implementation 'org.springframework.boot:spring-boot-starter-webmvc'

    // [RAG] Ollama 연동: OllamaChatModel(답변) + OllamaEmbeddingModel(임베딩) 빈 자동 생성
    //       설정 접두사: spring.ai.ollama.*
    implementation 'org.springframework.ai:spring-ai-starter-model-ollama'

    // [RAG] pgvector 벡터 저장소: PgVectorStore(VectorStore 구현체) 빈 자동 생성
    //       vector 확장/vector_store 테이블 생성, 유사도 검색 담당. 설정 접두사: spring.ai.vectorstore.pgvector.*
    implementation 'org.springframework.ai:spring-ai-starter-vector-store-pgvector'

    // [RAG] QuestionAnswerAdvisor 제공: 질문 시 VectorStore를 검색해 결과를 프롬프트에 자동 삽입
    implementation 'org.springframework.ai:spring-ai-vector-store-advisor'

    // PostgreSQL JDBC 드라이버 (AWS RDS 접속)
    runtimeOnly 'org.postgresql:postgresql'

    // @RequiredArgsConstructor 등 보일러플레이트 제거
    compileOnly 'org.projectlombok:lombok'
    annotationProcessor 'org.projectlombok:lombok'
}

dependencyManagement {
    imports {
        // Spring AI 모듈 버전 일괄 관리 (개별 의존성에 버전을 쓰지 않는 이유)
        mavenBom "org.springframework.ai:spring-ai-bom:${springAiVersion}"
    }
}
```

### 코드에서 쓰는 주요 Spring AI 클래스

| 클래스 | 패키지 | 어디서 | 역할 |
|---|---|---|---|
| `ChatClient` | `org.springframework.ai.chat.client` | `RagConfig`, `RagService` | LLM 호출용 고수준 클라이언트. 시스템 프롬프트·어드바이저를 기본값으로 묶어 빈으로 등록 |
| `QuestionAnswerAdvisor` | `org.springframework.ai.chat.client.advisor.vectorstore` | `RagConfig`, `RagService` | 질문 전 벡터 검색 → 프롬프트에 참고 자료 삽입. 검색된 문서는 응답 context의 `RETRIEVED_DOCUMENTS`에 담김 |
| `SearchRequest` | `org.springframework.ai.vectorstore` | `RagConfig` | 검색 조건 (`topK`, `similarityThreshold`) |
| `PromptTemplate` | `org.springframework.ai.chat.prompt` | `RagConfig` | RAG 프롬프트 템플릿 교체 |
| `VectorStore` | `org.springframework.ai.vectorstore` | `RagConfig`, `DocumentIngestionService` | 벡터 저장/검색 인터페이스 (실제 구현은 `PgVectorStore`) |
| `Document` | `org.springframework.ai.document` | 두 서비스 | 텍스트 + 메타데이터(`source`) 단위 |
| `TokenTextSplitter` | `org.springframework.ai.transformer.splitter` | `DocumentIngestionService` | 토큰 기준 청크 분할 |

### 프론트엔드 (`frontend/package.json`)

```jsonc
{
  "dependencies": {
    "vue": "^3.5.0",              // UI 프레임워크
    "vue-router": "^4.6.5",       // 화면 주소 (/c/:id, /knowledge, /admin/logs)
    "marked": "^15.0.12",         // 답변 마크다운 → HTML
    "dompurify": "^3.5.1"         // 모델 출력 HTML 정리 (XSS 방지)
  },
  "devDependencies": {
    "@vitejs/plugin-vue": "^5.2.0", // Vite에서 .vue 파일 처리
    "vite": "^6.0.0"                // 개발 서버(5173, /api 프록시) + 빌드
  }
}
```

---

## 4. 설정 (`application.properties`)

```properties
# 프로젝트 루트의 .env 를 프로퍼티로 읽는다 (없어도 에러 없음 = optional).
# .env 는 앱 시작 시에만 읽히므로 값을 바꾸면 앱을 재시작해야 한다.
spring.config.import=optional:file:.env[.properties]

# --- PostgreSQL (AWS RDS) ---
spring.datasource.url=jdbc:postgresql://${DB_HOST:localhost}:${DB_PORT:5432}/${DB_NAME:postgres}?sslmode=${DB_SSLMODE:require}
spring.datasource.username=${DB_USERNAME:postgres}
spring.datasource.password=${DB_PASSWORD:}

# --- pgvector ---
# true: 시작 시 CREATE EXTENSION vector + 아래 이름의 테이블/인덱스 자동 생성
spring.ai.vectorstore.pgvector.initialize-schema=true
# 근사 최근접 이웃 인덱스 종류 (HNSW: 검색 빠름, 데이터 적어도 무난)
spring.ai.vectorstore.pgvector.index-type=HNSW
# 유사도 계산 방식. 코사인 거리 (텍스트 임베딩에 일반적)
spring.ai.vectorstore.pgvector.distance-type=COSINE_DISTANCE
# 벡터 차원. 임베딩 모델 출력 차원과 반드시 같아야 함 (bge-m3 = 1024)
# 이미 만들어진 테이블의 차원은 바뀌지 않으므로, 모델을 바꾸면 새 테이블 이름을 쓰고 문서를 다시 임베딩한다.
spring.ai.vectorstore.pgvector.table-name=${VECTOR_TABLE:vector_store_bge_m3}
spring.ai.vectorstore.pgvector.dimensions=${EMBEDDING_DIMENSIONS:1024}

# --- Ollama (Google Colab) ---
# Colab에서 ngrok으로 노출한 주소. 끝에 / 붙이지 않기.
# ngrok 계정에 고정된 dev 도메인(*.ngrok-free.dev)이라 Colab 세션이 바뀌어도 그대로다.
spring.ai.ollama.base-url=${OLLAMA_BASE_URL:http://localhost:11434}
# 답변 생성 모델 (자유롭게 교체 가능)
spring.ai.ollama.chat.options.model=${OLLAMA_CHAT_MODEL:qwen2.5:7b}
# 낮을수록 문서에 충실하고 일관된 답변
spring.ai.ollama.chat.options.temperature=0.2
# 임베딩 모델 (바꾸면 dimensions 와 DB 테이블도 함께 바꿔야 함)
spring.ai.ollama.embedding.options.model=${OLLAMA_EMBEDDING_MODEL:bge-m3}
# 앱이 모델을 pull 하지 않음. Colab 노트북에서 미리 받아 둔다.
spring.ai.ollama.init.pull-model-strategy=never

# --- RAG (RagProperties 로 바인딩) ---
# 질문 한 번에 가져올 청크 수
rag.top-k=4
# 이 값(0~1) 미만 유사도의 청크는 버린다. 높이면 엄격, 낮추면 관련 없는 청크도 섞임
# 임베딩 모델마다 점수 분포가 달라서 모델을 바꾸면 다시 정해야 한다 (bge-m3 = 0.4)
rag.similarity-threshold=${RAG_SIMILARITY_THRESHOLD:0.4}

# --- CORS ---
# 패턴 방식(allowedOriginPatterns). 기본값은 localhost 의 모든 포트
app.cors.allowed-origins=${CORS_ALLOWED_ORIGINS:http://localhost:[*],http://127.0.0.1:[*]}
```

### 환경 변수 (`.env`, 원본은 `.env.example`)

| 변수 | 기본값 | 설명 |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | localhost / 5432 / postgres | RDS 엔드포인트, 포트, DB 이름 |
| `DB_USERNAME` / `DB_PASSWORD` | postgres / (빈값) | RDS 마스터 계정 |
| `DB_SSLMODE` | require | RDS는 SSL 필요 |
| `OLLAMA_BASE_URL` | http://localhost:11434 | Colab ngrok 주소 |
| `OLLAMA_CHAT_MODEL` | qwen2.5:7b | 답변 모델 |
| `OLLAMA_EMBEDDING_MODEL` | bge-m3 | 임베딩 모델 |
| `EMBEDDING_DIMENSIONS` | 1024 | 임베딩 차원 |
| `VECTOR_TABLE` | vector_store_bge_m3 | 벡터 테이블. 임베딩 모델마다 따로 씀 |
| `RAG_SIMILARITY_THRESHOLD` | 0.4 | 유사도 임계값 |
| `CORS_ALLOWED_ORIGINS` | http://localhost:[\*], http://127.0.0.1:[\*] | 허용할 프론트 주소. 쉼표로 여러 개, 포트 와일드카드 `[*]` 가능 |
| `ADMIN_TOKEN` | (빈값 = 관리자 API 꺼짐) | 질문 기록 조회, 문서 삭제·교체, 큰 문서 등록용 토큰 (`openssl rand -hex 24`) |
| `VITE_API_BASE_URL` (프론트) | (빈값 = 같은 도메인 /api) | `frontend/.env.production`, 빌드 시 고정됨 |

---

## 5. 코드 속 RAG 설정

### `RagConfig.java` — ChatClient 구성

```java
@Bean
ChatClient ragChatClient(ChatClient.Builder builder,   // Ollama 스타터가 만든 빌더
                         VectorStore vectorStore,       // pgvector 스타터가 만든 PgVectorStore
                         RagProperties properties) {    // rag.* 설정값
    QuestionAnswerAdvisor ragAdvisor = QuestionAnswerAdvisor.builder(vectorStore)
            .searchRequest(SearchRequest.builder()
                    .topK(properties.topK())                             // rag.top-k
                    .similarityThreshold(properties.similarityThreshold()) // rag.similarity-threshold
                    .build())
            // 기본 템플릿은 "문서에 없으면 답할 수 없다"고 하게 되어 있어서,
            // 문서가 없으면 일반 지식으로 답하는 하이브리드 템플릿으로 교체.
            // {query}, {question_answer_context} 자리표시자는 필수.
            .promptTemplate(new PromptTemplate(RAG_TEMPLATE))
            .build();
    return builder
            .defaultSystem(SYSTEM_PROMPT)   // 한국어 답변, 문서 우선, 없으면 일반 지식임을 밝힘
            .defaultAdvisors(ragAdvisor)    // 모든 호출에 RAG 검색 적용
            .build();
}
```

### `DocumentIngestionService.java` — 청크 분할

```java
TokenTextSplitter.builder()
        .withChunkSize(500)     // 청크 하나당 약 500 토큰
        .withChunkOverlap(50)   // 인접 청크끼리 50 토큰 겹침 (문맥 끊김 완화)
        .build();

// 메타데이터 "source" = 문서 이름/파일명. 답변의 출처 표시에 사용된다.
new Document(content, Map.of("source", source));
vectorStore.add(chunks);  // 이 시점에 임베딩 모델 호출 + DB 저장
```

### `RagService.java` — 출처 추출

```java
// QuestionAnswerAdvisor 가 검색한 문서를 응답 context 에 넣어 준다.
response.context().getOrDefault(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, List.of());
// → 각 문서의 metadata "source" 를 중복 제거해 sources 로 반환
```

---

## 6. API

| 메서드 | 경로 | 요청 | 응답 |
|---|---|---|---|
| POST | `/api/documents` | `{"source": "메모", "content": "..."}` | `{"source", "chunks"}` |
| POST | `/api/documents/upload` | multipart `file` (.txt / .md, UTF-8). 큰 문서와 이미 있는 문서의 교체는 헤더 `X-Admin-Token` 필요, 위 JSON 등록도 같음 | `{"source", "chunks"}` |
| POST | `/api/chat` | `{"question", "model"?, "messages"?: [{"role","content"}]}` (질문이 비면 400) | `{"answer", "sources": [...]}`. 질문과 답변은 `chat_log`에 저장 |
| POST | `/api/chat/stream` | 위와 같음 | SSE 이벤트 `meta`, `sources`, `thinking`, `delta`, `done`, `error`. 연결을 끊으면 "사용자가 중지함"으로 기록 |
| GET | `/api/models` | - | `{"default", "models": [{name, size, parameterSize, family}]}` (임베딩 모델 제외) |
| GET | `/api/documents` | - | `[{id, source, chunks, chars, uploadedAt}]` (id = `parent_document_id`) |
| GET | `/api/documents/{id}` | - | 문서의 청크 `[{id, index, content}]` |
| DELETE | `/api/documents/{id}` | 헤더 `X-Admin-Token` | `{"id", "deletedChunks"}` |
| GET | `/api/chats?page=0&size=20` | 헤더 `X-Admin-Token: <ADMIN_TOKEN>` | `{"total", "page", "items": [...]}` (최신순). 토큰이 틀리면 401, `ADMIN_TOKEN`이 비어 있으면 404 |

---

## 7. 바꿀 때 주의할 점

- **임베딩 모델 변경** → `EMBEDDING_DIMENSIONS`도 맞추고, 기존 `vector_store` 테이블을 삭제한 뒤 문서를 다시 등록해야 한다 (차원이 다르면 저장/검색 실패, 같아도 벡터 공간이 달라 검색 결과가 엉망이 됨).
- **답변 모델 변경** → `OLLAMA_CHAT_MODEL`만 바꾸면 된다. 단, Colab에서 `ollama pull` 해 두어야 한다 (`pull-model-strategy=never`).
- **Qwen3 생각 과정** → 스트리밍에서는 Ollama가 생각 과정을 따로 보내고 백엔드가 `thinking` 이벤트로 넘긴다. 화면에서 "생각 과정"으로 접어서 보여 준다 (설정에서 끌 수 있음).
- **이어지는 질문** → 문서 검색은 이번 질문만으로 하므로, "그 회사 대표는?" 같은 질문도 맞는 문서를 찾도록 직전 질문을 붙여서 검색한다 (`RagService.withPreviousQuestion`). 모델에는 최근 대화 10개를 같이 보낸다.
- **스트리밍이 한 번에 몰려 나옴** → nginx `proxy_buffering off`(`deploy/nginx-ragtest.conf`)와 `spring.mvc.async.request-timeout=300s`를 확인한다. nginx 설정을 바꿨으면 `deploy/deploy.sh --setup`을 다시 실행한다.
- **sources가 비어 있음** → 등록된 문서가 없거나, 유사도가 `rag.similarity-threshold` 미만이다. 임계값을 낮춰 볼 수 있다.
- **`/api/chat` 500** → 먼저 `curl -H "ngrok-skip-browser-warning: 1" $OLLAMA_BASE_URL/api/tags` 확인. `ERR_NGROK_8012`면 Colab에서 `ollama serve`가 죽은 것이므로 셀을 다시 실행한다.
