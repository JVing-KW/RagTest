# 개발 스펙

RagTest의 현재 기술 스택, 버전, 실행 환경을 정리한 문서입니다.
(기준: 2026-12-11, 커밋 `2607e68`)

- 저장소: https://github.com/JVing-KW/RagTest (`main`)
- 목적: 등록한 문서를 근거로 답하는 RAG 챗봇을 테스트한다. 관련 문서가 없으면 일반 지식으로 답하고, 그렇다는 사실을 답변에 밝힌다.
- 설정 상세는 [`rag-config.md`](rag-config.md), Colab 실행 방법은 [`colab-ollama.md`](colab-ollama.md), 진행 기록은 [`work-log.md`](work-log.md)를 참고하세요.

---

## 1. 시스템 구성

```
[Vue 프론트엔드 :5173]  ──/api──▶  [Spring Boot 백엔드 :8080]  ──HTTPS(ngrok)──▶  [Google Colab: Ollama :11434]
                                            │                                        qwen2.5:7b, bge-m3
                                            │                                        모델 파일: Google Drive
                                            ▼
                                  [AWS RDS PostgreSQL 18.3 + pgvector]
```

| 구성 요소 | 실행 위치 | 역할 |
|---|---|---|
| 프론트엔드 | 로컬 (`npm run dev`) / EC2 nginx | 사이드바 대화 목록, 스트리밍 채팅, 지식(문서) 관리, 질문 기록, 설정 |
| 백엔드 | 로컬 (IntelliJ 또는 `./gradlew bootRun`) | REST API, 문서 분할·임베딩·검색, LLM 호출 |
| LLM 서버 | Google Colab (T4 GPU) | Ollama로 답변 모델과 임베딩 모델 제공 |
| 터널 | Colab → ngrok | Colab의 Ollama를 고정 공개 주소(`*.ngrok-free.dev`)로 노출 |
| 벡터 DB | AWS RDS (ap-southeast-2, `database-1`) | `vector_store` 테이블에 청크와 벡터 저장 |

---

## 2. 백엔드

| 항목 | 버전 / 값 |
|---|---|
| 언어 | Java 21 (Gradle toolchain, 로컬 OpenJDK 21.0.3) |
| 빌드 | Gradle 9.9.3 (wrapper) |
| 프레임워크 | Spring Boot 4.2.0 |
| AI 프레임워크 | Spring AI 2.1.0 (BOM으로 버전 관리) |
| DB 드라이버 | PostgreSQL JDBC (Boot 관리 버전) |
| 기타 | Lombok |
| 패키지 | `com.example.ragtest` |
| 포트 | 8080 (기본값) |

### 주요 의존성
| 의존성 | 용도 |
|---|---|
| `spring-boot-starter-webmvc` | REST API |
| `spring-boot-starter-restclient` | Ollama HTTP 호출 |
| `spring-boot-starter-data-jpa` | DataSource 구성 (pgvector가 사용) |
| `spring-ai-starter-model-ollama` | 채팅 모델 + 임베딩 모델 |
| `spring-ai-starter-vector-store-pgvector` | 벡터 저장소 (`PgVectorStore`) |
| `spring-ai-vector-store-advisor` | `QuestionAnswerAdvisor` (RAG 검색 + 프롬프트 삽입) |
| `com.anthropic:anthropic-java` | Colab 이 꺼졌을 때 쓰는 예비 답변 모델 (Claude) |

### 소스 구성
| 파일 | 역할 |
|---|---|
| `config/RagConfig.java` | `ChatClient` 빈, 시스템 프롬프트, RAG 템플릿, 검색 조건 |
| `config/RagProperties.java` | `rag.top-k`, `rag.similarity-threshold` 바인딩 |
| `config/CorsConfig.java` | `/api/**` CORS 허용 (GET, POST, DELETE) |
| `config/AdminAuth.java` | 관리자 토큰 확인 |
| `service/DocumentIngestionService.java` | 원본 저장(버전·해시) → 같은 이름의 이전 청크 교체 → 청크 분할 → 임베딩 → 저장 (한 트랜잭션) |
| `law/LawChunker.java` | 법령을 조문·항 단위로 자르기, 기존 청크와 비교(추가·수정·그대로·삭제). ragbatch 에 같은 코드 |
| `document/DocumentRaw.java`, `document/DocumentRawRepository.java` | 문서 원본 엔티티와 저장소 |
| `document/IngestRequest.java`, `document/IngestRequestRepository.java` | 큰 문서 배치 대기열(`ingest_request`) 엔티티와 저장소 |
| `service/IngestQueueService.java` | 대기열 넣기·조회·다시 넣기, 같은 문서의 이전 대기 요청 취소 |
| `service/RagService.java` | 질문 → 답변 + 출처, `chat_log` 저장 (실패도 기록) |
| `chat/ChatLog.java`, `chat/ChatLogRepository.java` | 질문 기록 엔티티와 저장소 |
| `controller/RagController.java` | 질문 (`/api/chat`, `/api/chat/stream`, `/api/agent`), 빈 질문 400, 사용자 IP 추출 |
| `controller/DocumentController.java` | 문서 등록·목록·청크·삭제 |
| `controller/ModelController.java` | Ollama 모델 목록 |
| `service/DocumentQueryService.java` | 문서 단위 조회·삭제 (JdbcTemplate) |
| `controller/ChatLogController.java` | 질문 기록 조회 (`X-Admin-Token` 필요) |
| `agent/AgentService.java` | 에이전트 반복 (모델 호출 → 도구 실행 → 결과 추가, 최대 `agent.max-steps`회) |
| `agent/AgentTools.java` | 에이전트 도구: 문서 검색, 문서 목록, 현재 시각 |
| `llm/OllamaHealth.java` | Colab Ollama 응답 확인 (`/api/tags`, 3초 제한, 20초 캐시) |
| `llm/MacVectorSearch.java` | 예비 경로의 Mac 벡터 검색 (터널로 Mac 의 bge-m3 임베딩, 모델이 올라와 있을 때만, 뒤에서 모델 올리기) |
| `llm/ClaudeFallback.java` | 예비 답변 모델 (Anthropic Java SDK, 스트리밍, 거절 시 서버 측 fallback, 일일 사용 한도) |

### API
| 메서드 | 경로 | 요청 | 응답 |
|---|---|---|---|
| POST | `/api/documents` | `{"source", "content", "type"}` (JSON, `type` 선택: `law`) | `{"source", "version", "chunks", "replacedChunks", "status", "law"}`. `law` = 법령일 때 `{added, updated, unchanged, removed}` |
| POST | `/api/documents/upload` | multipart `file` (.txt / .md, UTF-8), `type`(선택: `law`). 큰 문서와 이미 있는 문서의 교체는 헤더 `X-Admin-Token` 필요, 위 JSON 등록도 같음(없으면 401) | 위와 같음 + `jobId`. `status`: `CREATED`, `UPDATED`(새 버전으로 교체), `UNCHANGED`(내용 같음), `RESTORED`(청크만 다시 만듦), `QUEUED`(청크가 많아 배치 대기열 `jobId` 에 넣음). 같은 문서를 배치 서버가 처리 중이면 409. 작은 문서는 Colab 이 꺼져 있으면 503 |
| GET | `/api/documents/jobs?limit`, `/api/documents/jobs/{id}` | - | 배치 대기열 `{id, source, version, status, written, total, attempts, createdAt, startedAt, endedAt, error}`. `status`: `PENDING` `RUNNING` `COMPLETED` `FAILED` `CANCELED` |
| POST | `/api/documents/jobs/{id}/restart` | - | 실패한 요청을 다시 `PENDING` 으로. 다음 배치 때 커밋한 청크 다음부터 이어서 처리. 같은 문서의 가장 최근 요청만 가능, 아니면 409 |
| POST | `/api/chat` | `{"question", "model"?, "messages"?}` | `{"answer", "sources"}` (`chat_log`에 저장) |
| POST | `/api/chat/stream` | 위와 같음 | SSE: `meta`, `sources`, `thinking`, `delta`, `done`, `error` |
| POST | `/api/agent` | 위와 같음 | `{"answer", "steps", "sources", "model", "elapsedMs"}` (도구를 쓰는 에이전트, `docs/agent-study/README.md`) |
| GET | `/api/models` | - | 모델 목록과 기본 모델 |
| GET | `/api/documents`, `/api/documents/{id}` | - | 문서 목록, 문서 청크 |
| DELETE | `/api/documents/{id}` | 헤더 `X-Admin-Token` | 문서 삭제 |
| GET | `/api/chats?page&size` | 헤더 `X-Admin-Token` | 저장된 질문 목록 (최신순) |

---

## 3. RAG 파라미터

| 항목 | 값 | 설정 위치 |
|---|---|---|
| 답변 모델 | `qwen2.5:7b` (약 4.7GB) | `OLLAMA_CHAT_MODEL` |
| temperature | 0.2 | `application.properties` |
| 임베딩 모델 | `bge-m3` (약 1.2GB) | `OLLAMA_EMBEDDING_MODEL` |
| 임베딩 차원 | 1024 | `EMBEDDING_DIMENSIONS` |
| 청크 크기 / 겹침 | 500 / 50 토큰 (`TokenTextSplitter`) | `DocumentIngestionService` |
| 검색 개수 (top-k) | 4 | `rag.top-k` |
| 유사도 임계값 (벡터 검색) | 0.5 (이보다 낮은 청크는 근거·출처 모두에서 뺌) | `RAG_SIMILARITY_THRESHOLD` |
| 관련도 임계값 (키워드 검색) | 0.34 | `RAG_KEYWORD_SIMILARITY_THRESHOLD` |
| 관련 조문 덧붙이기 | 켬, 최대 3개 (`docs/law-reference-changes.md`) | `RAG_LAW_REFERENCE`, `RAG_LAW_REFERENCE_MAX_EXTRA` |
| 거리 함수 / 인덱스 | 코사인 거리 / HNSW | `spring.ai.vectorstore.pgvector.*` |
| 답변 방식 | 하이브리드: 문서 우선, 없으면 일반 지식 + 안내 문구 | `RagConfig` |
| 모델 자동 다운로드 | 안 함 (`pull-model-strategy=never`) | Colab에서 미리 받아 둠 |

---

## 3-1. Colab 이 꺼졌을 때 (예비 경로)

Colab(Ollama)이 응답하지 않으면 답변은 Claude 가 만들고, 문서는 Mac 이 켜져 있으면 Mac 의 bge-m3 로 벡터 검색, 아니면 키워드로 찾습니다 (`RagService`).

| 기능 | Colab 켜짐 | Colab 꺼짐 |
|---|---|---|
| 채팅 (`/api/chat`, `/api/chat/stream`) | bge-m3 벡터 검색 + qwen2.5:7b | **Mac 벡터 검색**(`MacVectorSearch`, Mac 이 켜져 있고 모델이 올라와 있을 때) 또는 **키워드 검색**(`DocumentQueryService.keywordSearch`) + **Claude** (`ANTHROPIC_API_KEY` 가 있을 때) |
| 에이전트 (`/api/agent`) | qwen2.5:7b + 도구 | 503 |
| 문서 등록 | bge-m3 임베딩 | 503 |

- Mac 벡터 검색: Mac 이 EC2 로 SSH 역방향 터널을 연다(`deploy/install-mac-tunnel.sh`, launchd `com.ragtest.mac-tunnel`). EC2 의 `127.0.0.1:11435` → Mac 의 Ollama `127.0.0.1:11434`. 인터넷에 새로 여는 포트는 없음
  - 문서를 넣을 때와 같은 bge-m3 라 같은 테이블(`vector_store_bge_m3`)을 그대로 검색. 질문 문장·top-k·임계값은 Colab 경로와 같음
  - Mac(M1, 8GB)은 모델을 올리는 데 40~60초 걸리고, 올라온 뒤에는 임베딩 0.1~2초. 그래서 `GET /api/ps` 로 모델이 올라와 있을 때만 쓰고, 내려가 있으면 그 질문은 키워드 검색으로 답하면서 뒤에서 모델을 올림. 요청마다 `keep_alive`(기본 1시간)를 보내 계속 올려 둠
  - 상태 확인은 20초 동안 기억, 임베딩 응답이 10초를 넘거나 실패하면 키워드 검색으로
  - 설정: `BACKUP_EMBEDDING_URL`(EC2: `http://127.0.0.1:11435`, 비우면 꺼짐), `BACKUP_EMBEDDING_KEEP_ALIVE`(기본 `1h`)
- 키워드 검색: 질문에서 2글자 이상 낱말을 뽑고(조사·어미 제거, "사기죄 → 사기"처럼 죄·범 떼기, 흔한 말 제거, 최대 8개) 점수가 높은 청크부터 `top-k` 개
  - 점수 = Σ 낱말 가중치 × (본문 1 + 조문 제목 1 + 문서 이름 1) × (이번 질문 2, 직전 질문 1). 가중치는 드문 낱말일수록 높음(IDF: log(전체 청크 수 / 그 낱말이 든 청크 수) + 1)
  - 직전 질문 낱말은 이번 질문 낱말을 다 넣고 남은 자리만 채우고, 이번 질문 낱말이 하나도 안 맞는 청크는 뺌 (앞 대화 주제의 문서가 끼어들지 않게)
  - 관련도(화면의 "관련도", 0~1)는 순위 점수와 따로: 이번 질문 낱말 가중치 합 중 본문·조문 제목·문서 이름 어디에든 들어 있는 낱말의 비율. 문서에 없는 낱말도 합에는 넣음. `rag.keyword-similarity-threshold`(0.34)보다 낮으면 근거·출처에서 뺌
  - 확인 (2026-12-22, 사이트): 존속살해 → 제250조, 사기죄 → 제347조, 외환죄 예비 → 제101조 근거로 답변. 위브솔루션즈 인증, 오라클피부과 진료 시간도 문서 근거로 답변
- 비용 보호: IP 당 하루 20회, 전체 하루 200회. 넘으면 SSE `error` 이벤트로 안내
- 응답의 `meta.model` 과 `chat_log.model` 에 `claude-opus-5-5 (예비)` 처럼 표시

## 4. 데이터베이스

### 문서 등록과 버전
같은 이름의 문서를 다시 올리면 다음 순서로 처리합니다 (`DocumentIngestionService`).
1. 내용을 정규화(BOM 제거, 줄바꿈 통일, 줄 끝 공백 제거, NFC)하고 SHA-256 해시를 계산
2. 최신 원본과 해시가 같고 청크도 있으면 아무것도 하지 않음 (`UNCHANGED`)
3. 청크를 먼저 만들어 보고, 0개면 400으로 거절 (너무 짧은 내용)
4. 해시가 다르면 새 버전으로 원본 저장, 이전 버전은 `is_latest=false`
5. 같은 이름의 기존 청크를 모두 지우고 새 청크 저장 (청크 메타데이터에 `version`, `content_hash`)

3~5는 한 트랜잭션이라 임베딩(Ollama)이 실패하면 원본 저장과 기존 청크 삭제가 함께 취소됩니다 (2026-12-17 RDS에서 확인).
관리 화면에서 문서를 지워도 원본은 남고, 같은 내용을 다시 올리면 버전을 그대로 두고 청크만 다시 만듭니다 (`RESTORED`).
청크 id 는 (문서 이름, 버전, 순번)의 UUID 라서 같은 청크를 다시 넣으면 덮어씁니다(upsert). 재시작·재업로드해도 중복되지 않습니다.

### 법령은 조문·항 단위로 (`type=law`, `LawChunker`)
국가법령정보센터(law.go.kr)에서 받은 법령 본문을 조문·항 단위로 자르고, 개정본은 **바뀐 조·항만** 고칩니다.

- 청크 하나 = 항 하나(①, ② …). 항이 없는 조문은 조문 전체. 호(1. 2. …)는 항에 포함
- 청크 첫 줄에 법령 이름과 편·장·절 (예: `형법 제2편 각칙 > 제24장 살인의 죄`), 둘째 줄부터 `제250조(제목) ① …`
- "제5조 삭제" 처럼 삭제된 조문과 부칙은 청크를 만들지 않음 (부칙마다 제1조가 다시 나와 키가 겹침)
- 청크 id = (문서 이름, `law`, `제4조의2 제1항`)의 UUID. **버전이 들어가지 않아서** 개정돼도 같은 조·항은 같은 행이 수정(upsert)됨
- 메타데이터: `doc_type=law`, `chunk_key`, `article`, `article_title`, `paragraph`, `heading`, `law_title`, `effective_date`(`[시행 …]`), `chunk_hash`(청크 텍스트 SHA-256), `version`, `chunk_index`, `parent_document_id`(문서 하나로 묶기)
- 개정본을 같은 이름으로 올리면 원본은 새 버전으로 저장하고(`document_raw.doc_type=law`), 벡터 DB 의 `chunk_hash` 와 비교:

| 조·항 | 처리 |
|---|---|
| 새로 생김 | 임베딩 → insert |
| 내용이 바뀜 | 다시 임베딩 → 같은 행 update |
| 그대로 | 임베딩 없이 메타데이터(버전 등)만 update |
| 없어짐 (삭제된 조문, 예전 방식 청크) | delete |

- 바뀐(새로 생김 + 바뀜) 조·항이 `INGEST_BATCH_MIN_CHUNKS` 이상이면 아래 배치로. ragbatch 도 같은 비교를 해서 바뀐 조·항만 임베딩하고, 정리 단계에서 메타데이터 수정·삭제를 함. 재시작하면 다시 비교하므로 이미 고친 조·항은 건너뜀
- 같은 내용이라도 자르는 방식(일반 ↔ 법령)이 바뀌면 새 버전
- 확인 (2026-12-21, 실제 RDS 의 별도 테스트 테이블 + Mac `bge-m3`, 가상 법령): v1 배치 등록 9개 → v2 항 1개 수정은 같은 id 행의 임베딩만 바뀜(나머지 8개는 버전만) → v3 수정 1·신설 1·삭제 1 은 배치로 2개만 임베딩 → 같은 내용 재업로드 `UNCHANGED`

### 큰 문서는 배치 서버로 ([ragbatch](https://github.com/JVing-KW/ragbatch))
청크가 `INGEST_BATCH_MIN_CHUNKS`(기본 9개 ≈ 한글 A4 3장, 청크 1개 ≈ 600자) 이상이면 위 5번을 바로 하지 않습니다.

1. RagTest: 원본을 저장하면서 대기열 `ingest_request` 에 `PENDING` 으로 넣고 바로 `QUEUED` + `jobId` 로 응답. 임베딩이 필요 없어서 **Colab 이 꺼져 있어도 올릴 수 있음**
2. ragbatch (Mac, 매일 21:00): Mac 의 Ollama `bge-m3` 가 응답하면 `PENDING` 을 가져가(`RUNNING`) Spring Batch 로 처리
   - `embedStep`: 원본을 RagTest 와 같은 규칙으로 청크로 나눠 10개씩 임베딩 → 저장 → 커밋
   - `cleanupStep`: 새 버전 청크가 모두 들어간 뒤 같은 문서의 이전 버전 청크 삭제
3. 결과를 `COMPLETED` / `FAILED`(원인) 로 기록. RagTest 지식 화면이 대기열을 보여 줌

- 두 서버는 RDS 만 함께 쓰고 서로 직접 호출하지 않습니다
- 처리 전까지, 그리고 도중에 실패해도 이전 버전 청크가 남아 있어 검색은 계속됩니다 (처리 중에는 이전·새 버전 청크가 함께 검색될 수 있음)
- "다시 대기열에"(`POST /api/documents/jobs/{id}/restart`)를 누르면 다음 실행 때 마지막으로 커밋한 묶음 다음부터 이어 갑니다
- 같은 문서의 새 버전이 들어오면 아직 처리하지 않은 이전 요청은 `CANCELED`. 작은 새 버전을 바로 저장할 때도 마찬가지
- 같은 내용을 다시 올렸는데 청크가 모자라면(실패한 배치) `UNCHANGED` 가 아니라 다시 대기열에 넣습니다
- 청크 규칙(`chunksOf`, `LawChunker`)을 바꾸면 ragbatch 의 `ChunkSplitter`, `LawChunker` 도 같이 바꿔야 합니다 (양쪽 테스트가 같은 기대값으로 비교)
- 확인 (2026-12-21, 두 서버 + 가짜 임베딩 서버 + 별도 테스트 테이블): Colab 꺼짐에도 대기열 등록, 30청크 저장 후 실패 → 다시 넣기 → Ollama 꺼진 실행은 미룸 → 켜진 실행에서 나머지 33개만 처리

| 항목 | 값 |
|---|---|
| DBMS | PostgreSQL 18.3 (AWS RDS, ap-southeast-2) |
| 확장 | `vector` (pgvector) |
| 테이블 | `vector_store_bge_m3`: 문서 청크 (`id` uuid, `content` text, `metadata` json, `embedding` vector(1024), HNSW 인덱스). Spring AI가 자동 생성. 이름은 `VECTOR_TABLE` |
| | `vector_store`: 예전 `nomic-embed-text`(768차원) 데이터. 앱은 쓰지 않고 되돌릴 때를 위해 남겨 둠 |
| | `chat_log`: 질문 기록 (`question`, `answer`, `sources` text[], `elapsed_ms`, `client_ip`, `error`, `created_at`). JPA `ddl-auto=update`로 자동 생성 |
| | `document_raw`: 업로드한 문서 원본, 버전마다 한 행 (`doc_key`, `version`, `content`, `content_hash` SHA-256, `doc_type`(null = 일반, `law` = 법령), `is_latest`, `loaded_at`). JPA로 자동 생성 |
| | `ingest_request`: 큰 문서 배치 대기열 (`doc_key`, `version`, `total_chunks`, `status`, `attempts`, `error`, `requested_at`, `started_at`, `finished_at`). JPA로 자동 생성 |
| | `batch_job_instance`, `batch_job_execution`(+`_params`, `_context`), `batch_step_execution`(+`_context`): ragbatch 의 Spring Batch 실행 이력. ragbatch 가 자동 생성 |
| 접속 | SSL 필수 (`sslmode=require`), 접속 정보는 `.env` |
| 현재 데이터 | 문서 6개, 140개 청크 (2026-12-15) |

---

## 5. LLM 서버 (Google Colab)

| 항목 | 값 |
|---|---|
| 노트북 | `colab/ollama_server.ipynb` |
| 런타임 | T4 GPU |
| Ollama | 0.40.21 (실행할 때마다 최신 버전 설치) |
| 모델 저장 위치 | Google Drive `MyDrive/models/ollama` (`OLLAMA_MODELS`) |
| 터널 | pyngrok |
| 공개 주소 | 계정에 고정된 dev 도메인 `*.ngrok-free.dev` (세션이 바뀌어도 같음) |
| 인증 | Colab 보안 비밀 `NGROK_AUTHTOKEN` |
| 제약 | 사용하지 않으면 약 90분, 최대 약 12시간 뒤 세션 종료. 무료 ngrok은 터널을 한 번에 하나만 열 수 있음 |

---

## 6. 프론트엔드

| 항목 | 버전 / 값 |
|---|---|
| 프레임워크 | Vue 3.5.47, vue-router 4.6, marked 15, DOMPurify 3.5 |
| 빌드 도구 | Vite 6.4.6, `@vitejs/plugin-vue` 5.2.4 |
| 로컬 Node / npm | v23.6.1 / 11.11.0 |
| 개발 서버 | 5173, `/api` → `localhost:8080` 프록시 |
| 배포 시 백엔드 주소 | `VITE_API_BASE_URL` (`frontend/.env.production`, 빌드할 때 코드에 들어감) |
| 화면 | 사이드바(새 채팅, 검색, 날짜별 대화, 고정·이름 바꾸기·삭제) + 채팅(`/`, `/c/:id`) / 지식(`/knowledge`) / 질문 기록(`/admin/logs`), 라이트·다크 테마 |
| 대화 저장 | 브라우저 localStorage (기기마다 따로). 서버에는 질문 한 건씩 `chat_log`로 따로 저장 |
| 기타 | 답변은 SSE로 글자 단위 표시. 생각 과정은 접어서 표시. 출처 칩을 누르면 검색된 청크와 관련도 표시 |

---

## 7. 환경 변수

`.env`는 git에 올리지 않습니다. 백엔드는 `.env.example`, 프론트는 `frontend/.env.example`을 복사해서 만드세요.

| 변수 | 사용처 | 기본값 |
|---|---|---|
| `DB_HOST`, `DB_PORT`, `DB_NAME` | 백엔드 | localhost, 5432, postgres |
| `DB_USERNAME`, `DB_PASSWORD`, `DB_SSLMODE` | 백엔드 | postgres, (빈값), require |
| `OLLAMA_BASE_URL` | 백엔드 | http://localhost:11434 |
| `OLLAMA_CHAT_MODEL` | 백엔드 | qwen2.5:7b |
| `OLLAMA_EMBEDDING_MODEL` | 백엔드 | bge-m3 |
| `EMBEDDING_DIMENSIONS` | 백엔드 | 1024 |
| `VECTOR_TABLE` | 백엔드 | vector_store_bge_m3 |
| `RAG_SIMILARITY_THRESHOLD` | 백엔드 | 0.5 (벡터 검색) |
| `RAG_KEYWORD_SIMILARITY_THRESHOLD` | 백엔드 | 0.34 (키워드 검색) |
| `RAG_LAW_REFERENCE`, `RAG_LAW_REFERENCE_MAX_EXTRA` | 백엔드 | true, 3 (관련 조문 덧붙이기) |
| `AGENT_MAX_STEPS` | 백엔드 | 4 (에이전트 도구 사용 반복 한도) |
| `INGEST_BATCH_MIN_CHUNKS` | 백엔드 | 9 (청크가 이 수 이상이면 배치 대기열로) |
| `INGEST_ADMIN_MIN_CHUNKS` | 백엔드 | 9 (청크가 이 수 이상이면 등록할 때 관리자 토큰 필요) |
| `BACKUP_EMBEDDING_URL` | 백엔드 | (빈값 = 꺼짐). 예비 경로에서 쓸 Mac Ollama 주소. EC2 는 `http://127.0.0.1:11435` (Mac 터널) |
| `ANTHROPIC_API_KEY` | 백엔드 | (빈값 = 예비 모델 꺼짐). Colab 이 꺼져 있을 때만 Claude API 로 답함, 사용량만큼 과금 |
| `ANTHROPIC_MODEL`, `ANTHROPIC_EFFORT`, `ANTHROPIC_MAX_TOKENS` | 백엔드 | claude-opus-5-5, medium, 4096 |
| `ANTHROPIC_DAILY_LIMIT_PER_IP`, `ANTHROPIC_DAILY_LIMIT_TOTAL` | 백엔드 | 20, 200 (한국 시간 하루 기준 예비 모델 사용 한도, 서버 재시작 시 초기화) |
| `CORS_ALLOWED_ORIGINS` | 백엔드 | http://localhost:[\*], http://127.0.0.1:[\*] (포트 와일드카드) |
| `ADMIN_TOKEN` | 백엔드 | (빈값 = 질문 기록 조회, 문서 삭제·교체, 큰 문서 등록 꺼짐) |
| `VITE_API_BASE_URL` | 프론트 (빌드 시) | (빈값 = 같은 도메인의 `/api`) |

---

## 8. 실행 순서

1. **Colab**: `colab/ollama_server.ipynb`를 열고 **런타임 → 모두 실행**을 누릅니다.
2. **백엔드**: 프로젝트 루트에서 실행합니다.
   ```bash
   ./gradlew bootRun
   ```
   IntelliJ에서 `RagTestApplication`을 실행해도 됩니다.
3. **프론트엔드**: 아래 명령을 실행한 뒤 http://localhost:5173 으로 들어갑니다.
   ```bash
   cd frontend && npm install && npm run dev
   ```
   `npm install`은 처음 한 번만 하면 됩니다.
4. **연결 확인**
   ```bash
   curl -H "ngrok-skip-browser-warning: 1" $OLLAMA_BASE_URL/api/tags
   ```
   `$OLLAMA_BASE_URL`에는 `.env`에 넣은 ngrok 주소를 씁니다.

---

## 8-1. nginx 보호 (`deploy/nginx-ragtest.conf`)

바꾼 뒤 `deploy/deploy.sh --nginx` 로 반영합니다 (`nginx -t` 가 실패하면 이전 설정으로 되돌림).

| 항목 | 설정 |
|---|---|
| 스캐너 경로 | `/boaform`, `/cgi-bin`, `wp-*`, `.php`·`.env`·`.git` 등 → 응답 없이 연결 끊기(444) |
| 질문 API (`/api/chat`, `/api/chat/stream`, `/api/agent`) | IP 당 분당 10회 + 순간 5회 |
| 문서 등록·삭제 (POST/DELETE `/api/documents`) | IP 당 분당 6회 + 순간 3회 |
| 그 밖의 API | IP 당 초당 10회 + 순간 20회 |
| 동시 연결 | IP 당 20개 |
| 한도 초과 | 429 + JSON `{"status":429,"message":"요청이 너무 많습니다..."}` |

## 9. 현재 상태와 알려진 문제

| 항목 | 상태 |
|---|---|
| 전체 연결 (Colab ↔ 백엔드 ↔ 프론트, RDS) | 정상 |
| 문서 임베딩·검색 | 정상 (`bge-m3`. 한국어 질문 6개 모두 정답 청크가 상위 4개 안) |
| 답변 품질 | `qwen2.5:7b`로 바꾼 뒤 시험 질문에는 문서대로 답함. 문서에 없는 질문에 "일반 지식" 안내 문구를 빠뜨릴 때가 있음 |
| 답변 속도 | 보통 2~10초. Colab을 켠 뒤 첫 질문은 모델을 불러오느라 2분 넘게 걸릴 수 있음 |
| 업로드 형식 | `.txt`, `.md`만 지원 (UTF-8) |
| 테스트 코드 | 단위 테스트 `DocumentIngestionServiceTest`(DB·Ollama 불필요). 앱 전체를 띄우는 `RagTestApplicationTests`는 `@Tag("integration")`이라 `./gradlew test -Pintegration`일 때만 실행 |
| 배포 | EC2에 배포됨 (`deploy/deploy.sh`) |
