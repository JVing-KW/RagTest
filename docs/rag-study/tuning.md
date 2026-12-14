# RAG 튜닝 가이드

RagTest의 검색과 답변 품질을 조절하는 방법을 정리했습니다. 2026-12-15 설정 기준입니다.

- 그래프 RAG는 [graph-rag.md](graph-rag.md), 현재 설정 설명은 [../rag-config.md](../rag-config.md)를 보세요.

## 1. 원칙

1. **먼저 재고, 그다음에 바꿉니다.** 평가 질문이 없으면 좋아졌는지 알 수 없습니다.
2. **한 번에 하나만 바꿉니다.** 두 개를 같이 바꾸면 무엇 때문에 달라졌는지 모릅니다.
3. **검색과 답변을 나눠서 봅니다.** 정답 청크를 못 찾았는데 프롬프트를 고치는 것은 소용이 없습니다.

| 증상 | 원인이 있는 곳 | 먼저 볼 것 |
|---|---|---|
| 출처에 엉뚱한 문서가 나옴 | 검색 | 청크, 임베딩, 하이브리드 검색 |
| 정답 청크가 5~20위에 있음 | 검색 순서 | top-k 늘리기, 재정렬 |
| 출처는 없는데 문서에는 답이 있음 | 임계값 | `rag.similarity-threshold` 낮추기 |
| 출처는 맞는데 답이 틀림 | 답변 | 프롬프트, 답변 모델, 컨텍스트 길이 |
| 문서에 없는 내용을 지어냄 | 답변 | 프롬프트, 검색 결과가 없을 때의 처리 |

## 2. 조절할 수 있는 값

| 값 | 현재 | 위치 | 바꾸면 | 문서 재임베딩 |
|---|---|---|---|---|
| top-k | 4 | `rag.top-k` | 늘리면 정답을 놓칠 확률은 줄고, 무관한 글과 응답 시간은 늘어남 | 불필요 |
| 유사도 임계값 | 0.4 | `RAG_SIMILARITY_THRESHOLD` | 높이면 엄격해지고, 너무 높이면 정답도 버림 | 불필요 |
| 프롬프트 | `SYSTEM_PROMPT`, `RAG_TEMPLATE` | `RagConfig.java` | 문서에 충실한 정도, 말투, 안내 문구 | 불필요 |
| temperature | 0.2 | `application.properties` | 낮을수록 일관된 답 | 불필요 |
| 컨텍스트 길이 (`num_ctx`) | 지정 안 함 | `OllamaChatOptions` | 아래 설명 | 불필요 |
| 답변 모델 | `qwen2.5:7b` | `OLLAMA_CHAT_MODEL` | 답변 품질과 속도 | 불필요 |
| 청크 크기 / 겹침 | 500 / 50 토큰 | `DocumentIngestionService.java` | 작으면 정확히 찾지만 맥락이 끊기고, 크면 그 반대 | **필요** |
| 임베딩 모델 | `bge-m3` | `OLLAMA_EMBEDDING_MODEL` | 검색 품질 전체 | **필요** |

**컨텍스트 길이 주의**: Ollama는 VRAM이 24GB보다 작으면 기본값이 4,096토큰입니다. Colab T4(16GB)가 여기에 해당합니다. 지금은 청크 4개(약 2,000토큰)에 이전 대화와 답변이 더해집니다. top-k를 8 이상으로 올리거나 대화가 길어지면 앞부분이 잘릴 수 있으니 `num_ctx`를 8192 정도로 함께 올리세요.

## 3. 지금 데이터에서 보이는 문제

실제 DB의 청크 140개를 보고 찾은 것입니다.

1. **제목과 내용이 떨어집니다.** 글자 수 기준으로 자르기 때문에 `[오라클피부과 경기광주점] 진료 과목` 같은 제목이 앞 청크에 남고, 다음 청크는 문장 중간에서 시작합니다. 뒤 청크만 보면 어느 시술 이야기인지 알 수 없습니다.
2. **필요 없는 글자가 섞여 있습니다.** 오라클 문서의 `=====` 50자와, `듄.txt`의 `dune ver6 dune ver3` 같은 웹 페이지 이미지 이름이 내용과 함께 임베딩됩니다.
3. **한글이 깨집니다.** 140개 중 38개 청크가 깨진 글자(`�`)로 시작합니다. `듄.txt`가 19개, 오라클 문서가 14개입니다. 오라클 원본 파일에는 없으니, 청크를 겹쳐 자를 때 한글 한 글자의 중간이 잘린 것으로 보입니다.
4. **임계값만으로는 나눌 수 없습니다.** 정답 청크는 0.43까지 내려가는데, 무관한 질문의 1위는 0.37~0.51입니다. 예를 들어 "안녕하세요"가 0.511입니다.
5. **안내 문구를 빠뜨립니다.** 검색 결과가 없는데도 "일반 지식으로 답변합니다"를 적지 않을 때가 있습니다. 모델에게 부탁하지 말고 서버가 직접 붙이면 확실합니다.

## 4. 내일 할 순서

### 1단계. 평가 질문 만들기 (가장 중요)
문서마다 5개쯤, 모두 20~30개를 만듭니다. 아래 종류를 섞으세요.

| 종류 | 예 | 확인할 것 |
|---|---|---|
| 사실 확인 | 발톱무좀 레이저는 몇 번 받아야 돼? | 정답 청크가 상위 k개 안에 있는가 |
| 다른 표현 | 발톱 곰팡이 치료 횟수는? | 문서와 단어가 달라도 찾는가 |
| 이어지는 질문 | (PCN 질문 뒤에) 그 회사 대표는 누구야? | 앞 대화를 반영하는가 |
| 여러 곳을 합치는 질문 | 마취가 필요 없는 시술을 모두 알려줘 | top-k 4개로 부족하지 않은가 |
| 문서에 없는 질문 | 김치찌개 끓이는 법 | 지어내지 않고 안내 문구를 붙이는가 |

질문마다 **정답이 들어 있는 문장**을 적어 두면 자동으로 채점할 수 있습니다. 그 문장이 다른 청크에도 나오면 엉뚱한 청크를 찾아도 정답으로 처리되니, 한 곳에만 있는 문장을 고르세요.

질문은 [`scripts/rag-eval/questions.json`](../../scripts/rag-eval/questions.json)에 추가합니다. 16개가 들어 있습니다.
```bash
node scripts/rag-eval/eval.mjs --check   # 정답 문장이 청크에 있는지 검사
node scripts/rag-eval/eval.mjs           # Hit@k, MRR 측정
```
자세한 사용법은 [평가 스크립트 설명](../../scripts/rag-eval/README.md)에 있습니다.

기록할 지표:
- **Hit@k**: 정답 청크가 상위 k개 안에 든 질문의 비율
- **MRR**: 1/정답 순위의 평균. 정답이 위에 있을수록 높음
- **답변 정확도**: 직접 읽고 O/X. 처음에는 이것으로 충분합니다

### 2단계. 재임베딩이 필요 없는 값부터
top-k와 임계값은 평가 스크립트의 `--top-k`, `--threshold`로 먼저 비교하면 빠릅니다. 실제 답변은 로컬 백엔드를 실행할 때 값을 바꿔서 봅니다.
```bash
./gradlew bootRun --args='--rag.top-k=8 --rag.similarity-threshold=0.35'
```

| 실험 | 값 |
|---|---|
| A (기준) | top-k 4, 임계값 0.4 |
| B | top-k 8, 임계값 0.4, `num_ctx` 8192 |
| C | A, B 중 좋은 쪽에서 임계값만 0.35 / 0.45 |
| D | 프롬프트 순서를 "참고 자료 → 질문"으로 |

### 3단계. 청크 자르기 개선
효과가 가장 클 것으로 예상합니다.
- `[제목]`이나 빈 줄 기준으로 먼저 나누고, 긴 것만 다시 자릅니다.
- 토큰 대신 문장이나 줄 단위로 겹치게 해서 글자가 깨지지 않게 합니다.
- 모든 청크 앞에 문서 이름과 섹션 제목을 붙입니다.
- `=====` 구분선과 웹 페이지의 메뉴·이미지 이름은 넣기 전에 지웁니다.

로컬과 서버가 같은 DB를 씁니다. 청크 실험은 반드시 **다른 테이블**에서 하세요. 로컬에서 다른 이름으로 실행하면 앱이 테이블을 새로 만듭니다.
```bash
./gradlew bootRun --args='--spring.ai.vectorstore.pgvector.table-name=vector_store_exp1'
```

### 4단계. 검색 구조 추가 (필요할 때만)

| 방법 | 해결하는 문제 | RagTest에서 하는 방법 |
|---|---|---|
| 하이브리드 검색 | `인모드`, `PCN` 같은 고유명사를 놓침 | pgvector 검색과 키워드 검색 결과를 합침. 우리 RDS에서 `pg_bigm`(두 글자 단위, 한국어에 맞음)과 `pg_trgm`을 설치할 수 있음 |
| 재정렬 (rerank) | 정답이 5~20위에 있음 | 20개를 찾은 뒤 다시 채점해 4개만 사용. Spring AI 2.1.0의 `DecisionDocumentReranker`와 `OllamaDecisionModel`로 가능. 문서마다 모델을 한 번씩 불러서 느려짐 |
| 질문 다시 쓰기 | 이어지는 질문, 짧은 질문 | `CompressionQueryTransformer`, `RewriteQueryTransformer`. 지금은 직전 질문을 그대로 붙이는 방식 |
| 질문 여러 개로 늘리기 | 표현이 달라서 못 찾음 | `MultiQueryExpander` |
| 문서 필터 | 다른 문서가 섞임 | `QuestionAnswerAdvisor.FILTER_EXPRESSION`으로 `source` 지정 |

하이브리드 검색 외에는 `org.springframework.ai:spring-ai-rag` 의존성을 추가하고 `QuestionAnswerAdvisor`를 `RetrievalAugmentationAdvisor`로 바꾸는 작업이 필요합니다(문서 필터는 지금 구조에서도 가능).

Ollama API 문서에는 재정렬 전용 기능이 없습니다. `bge-reranker-v2-m3` 같은 전용 모델을 쓰려면 Colab에서 파이썬으로 따로 띄워야 합니다.

## 5. 실험 기록 양식

| 날짜 | 바꾼 것 | Hit@4 | MRR | 답변 정확도 | 평균 응답 시간 | 결론 |
|---|---|---|---|---|---|---|
| 2026-12-15 | 기준: bge-m3, top-k 4, 임계값 0.4 | 6/6 | 0.83 | 6/6 | 첫 질문 제외 2~10초 | 질문이 6개뿐이라 늘려야 함 |

## 6. 참고할 오픈소스

2026-12-15에 GitHub에서 주소와 관리 상태를 확인했습니다.

**먼저 볼 것**

| 이름 | 쓸모 |
|---|---|
| [Spring AI RAG 문서](https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html) | 우리 코드에 바로 쓸 수 있는 기능 설명 |
| [NirDiamant/RAG_Techniques](https://github.com/NirDiamant/RAG_Techniques) | 기법별 예제 노트북 40여 개. `choose_chunk_size`, `contextual_chunk_headers`, `fusion_retrieval`, `reranking`부터 추천. **비상업용 라이선스**라 코드를 가져다 쓸 때 주의 |
| [pgvector 하이브리드 검색](https://github.com/pgvector/pgvector#hybrid-search) | 벡터 검색과 키워드 검색을 합치는 방법 |

**평가 도구**

| 이름 | 쓸모 |
|---|---|
| [ragas](https://github.com/vibrantlabsai/ragas) | RAG 전용 평가 지표 (Python) |
| [promptfoo](https://github.com/promptfoo/promptfoo) | 프롬프트와 모델을 표로 비교 |
| [deepeval](https://github.com/confident-ai/deepeval) | 테스트 코드처럼 쓰는 LLM 평가 |
| [Spring AI 평가 문서](https://docs.spring.io/spring-ai/reference/api/testing.html) | `RelevancyEvaluator`, `FactCheckingEvaluator`를 자바 테스트에서 사용 |

작은 모델(7B)에게 채점을 맡기면 점수가 부정확할 수 있으니 처음에는 직접 채점하는 편이 낫습니다.

**모델과 완성된 제품**

| 이름 | 쓸모 |
|---|---|
| [FlagEmbedding](https://github.com/FlagOpen/FlagEmbedding) | `bge-m3`와 reranker를 만든 곳. 하이브리드 검색 후 재정렬을 권장 |
| [bge-reranker-v2-m3](https://huggingface.co/BAAI/bge-reranker-v2-m3) / [한국어 조정판](https://huggingface.co/dragonkue/bge-reranker-v2-m3-ko) | 재정렬 모델 |
| [RAGFlow](https://github.com/infiniflow/ragflow) | 문서 구조를 살린 청크 나누기를 참고하기 좋음 |
| [LangChain4j](https://github.com/langchain4j/langchain4j) | 자바로 된 다른 RAG 구현 |
