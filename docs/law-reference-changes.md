# 관련 조문 덧붙이기: 변경 소스 정리

작성 2026-12-25 · 상태: **배포 완료** (커밋 `04e9d90`) · 설계: [law-reference-design.md](law-reference-design.md)

검색으로 찾은 형법 조문에, 번호로 연결된 조문을 최대 3개 덧붙여 모델에 넘깁니다.
제352조(미수범)를 찾으면 그것이 가리키는 제347조(사기)를, 제250조(살인)를 찾으면 그것을 가리키는 제255조(예비, 음모)를 붙이는 식입니다.

## 1. 흐름

```
질문 → 검색 (벡터 또는 키워드, 그대로) → LawReferenceExpander → 원래 결과 + 관련 조문 최대 3개 → 모델
```

| 경로 | 덧붙이는 곳 |
|---|---|
| Colab 켜짐 (벡터 검색 + qwen) | `RagConfig` 가 `LawReferenceVectorStore` 로 벡터 저장소를 감쌈 |
| Colab 꺼짐 (Mac 벡터 또는 키워드 검색 + Claude) | `RagService.fallbackDocuments` |

에이전트(`/api/agent`)의 문서 검색 도구에는 적용하지 않았습니다.

## 2. 바뀐 파일

| 파일 | 구분 | 내용 |
|---|---|---|
| `law/LawReferences.java` | 새로 | 조문 본문에서 참조를 규칙으로 뽑기 |
| `service/LawReferenceExpander.java` | 새로 | 참조 색인, 관련 조문 고르기와 덧붙이기 |
| `service/LawReferenceVectorStore.java` | 새로 | 벡터 검색 결과에 덧붙이는 껍데기 (Colab 경로) |
| `service/DocumentQueryService.java` | 수정 | `lawSignature()`, `lawChunks()` 추가 |
| `service/RagService.java` | 수정 | 예비 경로에 연결, `SourceChunk` 에 `relatedTo` 추가 |
| `config/RagConfig.java` | 수정 | 벡터 저장소를 감싸서 어드바이저에 전달 |
| `config/RagProperties.java` | 수정 | `rag.law-reference.*`, `rag.keyword-similarity-threshold` 설정 |
| `application.properties` | 수정 | 설정 기본값 |
| `frontend/src/views/ChatView.vue` | 수정 | 출처 창에 "관련 조문 · 제352조와 연결" 표시 |
| `LawReferencesTest`, `LawReferenceExpanderTest` | 새 테스트 | 뽑기 규칙과 실제 형법 전체 검사, 우선순위·중복·끄기·실패 |
| `frontend/src/components/ChatMessage.vue` | 수정 | 출처를 가리는 기준 0.34 |
| `KeywordSearchEvalTest`, `scripts/rag-eval/questions-law.json` | 새로 | 키워드 검색 기준을 재는 평가 (7장) |
| `AgentServiceTest.java` | 수정 | `RagProperties` 생성자 인자 추가 |

`DocumentQueryService`, `RagService`, `application.properties` 에는 이 작업 전부터 커밋하지 않은 다른 변경(Mac 벡터 검색, 관련도 기준 0.5)도 있습니다. 여기에는 이번에 바꾼 부분만 적었습니다.

## 3. 핵심 소스

### 덧붙이기 (`LawReferenceExpander.expand`)

원래 검색 결과는 줄이거나 바꾸지 않습니다. 실패하면 검색 결과만 씁니다.

```java
    /** 검색 결과(관련도 순) 뒤에 관련 조문을 최대 max-extra 개 붙인다. 원래 결과는 줄이거나 바꾸지 않는다 */
    public List<Document> expand(String question, List<Document> found) {
        if (!settings.enabled() || settings.maxExtra() < 1 || found == null || found.isEmpty()) {
            return found;
        }
        try {
            List<Document> related = related(question, found, currentIndex(), settings.maxExtra());
            if (related.isEmpty()) {
                return found;
            }
            log.info("관련 조문 {}건 추가: {}", related.size(),
                    related.stream().map(d -> d.getMetadata().get("article")).toList());
            List<Document> all = new ArrayList<>(found);
            all.addAll(related);
            return List.copyOf(all);
        } catch (RuntimeException e) {
            log.warn("관련 조문 추가 실패 (검색 결과만 사용): {}", e.getMessage());
            return found;
        }
    }
```

### 우선순위 (`LawReferenceExpander.Candidate`)

```java
        static final Comparator<Candidate> ORDER = Comparator
                .comparing((Candidate c) -> !c.mentioned)
                .thenComparing(Candidate::chapter)
                .thenComparing(c -> -c.linkedHits.size())
                .thenComparingInt(Candidate::rank)
                .thenComparingInt(Candidate::tier)
                .thenComparingInt(c -> c.chunks.getFirst().index());
```

1. 질문에 번호나 제목 낱말이 나온 조문 ("미수" → 미수범)
2. "본장의 죄"처럼 장 전체를 가리키는 참조는 뒤로
3. 검색된 조문 여러 개와 연결된 조문
4. 검색 순위가 높은 조문과 연결된 것
5. 같은 장에서 가리키는 조문 → 가리켜지는 조문 → 다른 장에서 가리키는 조문

### 색인을 다시 만드는 기준 (`DocumentQueryService.lawSignature`)

질문마다 이 값을 확인하고, 바뀌었을 때만 법령 청크를 다시 읽습니다. ragbatch 가 DB 를 고쳐도 반영됩니다.

```java
    /** 법령 청크가 바뀌었는지 알아보는 값: 문서마다 이름, 청크 수, 가장 낮은·높은 버전 */
    public String lawSignature() {
        return String.join("|", jdbc.queryForList("""
                select concat_ws(':', metadata->>'source', count(*),
                                 min((metadata->>'version')::int), max((metadata->>'version')::int))
                from %s
                where metadata->>'doc_type' = 'law'
                group by metadata->>'source'
                order by 1
                """.formatted(table), String.class));
    }
```

### 예비 경로 연결 (`RagService`)

```java
    private List<Document> fallbackDocuments(ChatCommand cmd) {
        return lawReferenceExpander.expand(withPreviousQuestion(cmd), searchFallback(cmd));
    }
```

### Colab 경로 연결 (`RagConfig`)

```java
QuestionAnswerAdvisor ragAdvisor = QuestionAnswerAdvisor
        .builder(new LawReferenceVectorStore(vectorStore, lawReferenceExpander))
```

### 설정 (`RagProperties`)

```java
package com.example.ragtest.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "rag")
public record RagProperties(int topK, double similarityThreshold,
                            @DefaultValue("0.34") double keywordSimilarityThreshold, @DefaultValue LawReference lawReference) {

    /** 찾은 법령 조문에 번호로 연결된 조문을 덧붙일지, 최대 몇 개까지 */
    public record LawReference(@DefaultValue("true") boolean enabled, @DefaultValue("3") int maxExtra) {
    }
}
```

| 환경 변수 | 기본값 | 뜻 |
|---|---|---|
| `RAG_LAW_REFERENCE` | `true` | `false` 면 끔 |
| `RAG_LAW_REFERENCE_MAX_EXTRA` | `3` | 덧붙일 최대 개수 |

## 4. 뽑기 규칙 (`LawReferences`)

| 원문 | 결과 |
|---|---|
| `제250조, 제252조 및 제253조의 미수범` | 제250조, 제252조, 제253조 |
| `제347조 내지 전조의 죄` | 제347조부터 바로 앞 조문까지, 실제로 있는 조문만 |
| `전2조의 미수범` | 앞의 두 조문 |
| `제166조제2항 또는 전조제2항` | 그 항만 |
| `본장의 규정(제98조의2는 제외한다)` | 같은 장 전체에서 제98조의2 제외 |
| `제1항`, `전항`, `「형사소송법」 제224조` | 잇지 않음 |

실제 형법(조문·항 574개)에서 참조 640개를 뽑았습니다. 본문에 나온 "제N조" 중 잇지 않은 것은 제외 조문 1건(제98조의2)과 다른 법률 2건뿐이고, 모두 의도한 것입니다.

## 5. 설계와 다른 점

| 설계 | 구현 | 이유 |
|---|---|---|
| `law_reference` 테이블에 저장 | 서버 메모리에 색인 | 운영 DB 와 ragbatch 를 바꾸지 않아도 되고, 이미 등록된 형법에 바로 적용됨. 청크와 참조가 어긋날 일도 없음 |
| ragbatch 에 같은 코드 | 필요 없음 | 색인을 청크에서 직접 만듦 |
| 같은 장 처벌 규정이 1순위 | 질문에 나온 조문, 여러 결과와 연결된 조문이 먼저 | 관련 없는 조문(강도 등)이 붙는 것을 줄이려고 |

## 6. 확인 결과

로컬 서버에서 실제 DB 로 확인했습니다. 답변은 Claude 예비 모델입니다.

| 질문 | 벡터 검색: 덧붙인 조문 | 키워드 검색: 덧붙인 조문 |
|---|---|---|
| 존속살해 미수도 처벌돼? | 제253조, 제252조, 제255조 (제250조·제254조는 이미 검색됨) | **제254조**, 제253조, 제255조 |
| 사기 미수도 처벌돼? | 제351조, 제347조의2, 제348조의2 (제347조는 이미 검색됨) | **제347조**, 제347조의2, 제348조 |
| 살인을 준비만 해도 처벌돼? | **제250조**, 제88조, 제253조 | 없음 (검색 결과 0건) |
| 사기를 상습으로 하면 형이 어떻게 돼? | 제352조, 제342조, 제333조 (제347조·제351조는 이미 검색됨) | **제347조**, 제352조, 제347조의2 |
| 신분이 없는 사람이 공범이면? | **제32조** | **제30조, 제31조, 제32조** |

앞선 버전에서 확인한 "정당방위" 질문에는 아무것도 붙지 않았습니다. 자동 테스트 52개는 모두 통과했습니다.

## 7. 키워드 검색 기준 분리

키워드 검색에도 벡터 검색용 기준 0.5 를 쓰면 "존속살해 미수"의 제250조(관련도 0.48)가 빠지고 내란죄 조문이 붙었습니다. 그래서 두 가지를 바꿨습니다.

1. **관련도 계산** (`DocumentQueryService.keywordSearch`): 문서에 없는 낱말도 분모에 넣음. 전에는 "손흥민 어느 팀이야?"가 "어느"만 맞아도 관련도 1.0 이었음
2. **기준 분리** (`rag.keyword-similarity-threshold`, 기본 0.34, 환경 변수 `RAG_KEYWORD_SIMILARITY_THRESHOLD`): `RagService.keywordDocuments` 에서 사용. 화면이 출처를 가리는 값(`ChatMessage.vue`)도 0.34 로 맞춤

질문 44개(문서에 답이 있는 것 33개, 없는 것 11개)를 실제 DB 로 쟀습니다. 상위 4개 안에 정답이 있는 질문은 22개입니다.

| 계산 / 기준 | 정답 유지 | 문서에 없는 질문에 근거가 붙음 |
|---|---|---|
| 예전 계산 / 0.50 | 20 / 22 | 8 / 11 |
| 새 계산 / 0.30 | 21 / 22 | 7 / 11 |
| **새 계산 / 0.34** | **21 / 22** | **4 / 11** |
| 새 계산 / 0.40 | 19 / 22 | 4 / 11 |
| 새 계산 / 0.45 | 18 / 22 | 1 / 11 |

다시 재기: `./gradlew test -Pintegration --tests '*KeywordSearchEvalTest' -i` (읽기만 하고 LLM 은 쓰지 않음). 문서를 많이 추가하면 다시 재야 합니다.

## 8. 남은 한계

- 나머지 11개 질문은 기준과 상관없이 정답이 상위 4개에 없습니다. "훔치면" → 절도, "횡령하면" → 횡령처럼 말이 다르거나 어미가 붙은 경우입니다.

- **첫 검색이 틀리면 관련 조문도 틀립니다.** 키워드 검색의 "살인을 준비만 해도"는 검색 결과가 없어 붙일 것도 없습니다.
- Colab 경로(qwen2.5:7b)는 Colab 이 꺼져 있어 실제 답변을 확인하지 못했습니다.
- 변호사시험 문제처럼 긴 질문의 검색은 이 기능으로 나아지지 않습니다. 지문별로 나눠 검색하는 작업이 따로 필요합니다.
