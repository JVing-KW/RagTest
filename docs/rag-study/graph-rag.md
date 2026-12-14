# 그래프 RAG 정리

튜닝 방법은 [tuning.md](tuning.md)를 보세요. 도구 정보는 2026-12-15에 각 저장소에서 확인했습니다.

## 1. 그래프 RAG란

지금의 RAG는 질문과 **비슷한 글 조각**을 찾습니다. 그래프 RAG는 문서에서 **사람·장소·개념(노드)과 그 관계(선)** 를 미리 뽑아 두고, 관계를 따라가며 답을 찾습니다.

```
[벡터 RAG]   문서 → 청크 → 임베딩 → 비슷한 청크 검색 → 답변

[그래프 RAG] 문서 → 청크 → LLM이 개체·관계 추출 → 그래프 저장 → (그룹별 요약)
             질문 → 관련 개체 찾기 → 연결된 관계·원문 모으기 → 답변
```

예 (듄 세계관으로 만든 이해용 예시이며, `듄.txt`에서 실제로 뽑은 결과는 아닙니다):
```
(폴 아트레이데스) ─아들→ (레토 공작)
(폴 아트레이데스) ─사는 곳→ (아라키스) ─생산→ (스파이스)
```
"폴의 아버지가 다스린 곳에서 나는 자원은?"처럼 여러 관계를 이어야 하는 질문에서 유리합니다.

## 2. 벡터 RAG와 비교

| | 벡터 RAG (지금) | 그래프 RAG |
|---|---|---|
| 잘하는 질문 | "발톱무좀은 몇 번 치료해?" | "등장인물 관계를 정리해줘", "문서 전체의 핵심 주제는?" |
| 문서 등록 | 임베딩만, 빠름 | 청크마다 LLM 호출, 느림 |
| 문서 수정 | 해당 청크만 교체 | 그래프와 요약도 갱신 |
| 품질을 좌우하는 것 | 청크, 임베딩 모델 | 관계를 뽑는 LLM의 성능 |
| 운영 | pgvector 하나 | 그래프 저장소와 추출 과정 추가 |

## 3. 우리 문서에 필요한가

| 문서 | 그래프 RAG | 이유 |
|---|---|---|
| `듄.txt` | 가장 잘 맞음 | 영화 문서라 인물, 배우, 감독, 가문의 관계가 많음. 메뉴와 평점 같은 글자를 먼저 지워야 함 |
| 젠더 트러블 | 시도해 볼 만함 | 개념 사이의 관계, 전체 주제 질문 |
| 오라클피부과 | 필요성 낮음 | 시술별 사실 확인이 대부분 |
| `pcn.txt`, `huggingface.txt`, `ollma.txt` | 필요 없음 | 짧음 |

**추천: 먼저 [기본 튜닝](tuning.md)을 하고, 그래프 RAG는 `듄.txt` 하나로 따로 실험합니다.** 지금 실패하는 원인은 대부분 청크와 검색 순서라서 그래프로 바꿔도 해결되지 않습니다.

## 4. 오픈소스 비교

| 이름 | 특징 | Ollama | 라이선스 |
|---|---|---|---|
| [LightRAG](https://github.com/HKUDS/LightRAG) | 그래프와 벡터를 함께 검색. 웹 화면과 API 서버 포함. 활발히 개발 중. [논문](https://arxiv.org/abs/2410.05779) | 지원 | MIT |
| [nano-graphrag](https://github.com/gusye1234/nano-graphrag) | 약 1,100줄이라 **원리를 읽고 배우기에 가장 좋음**. 마지막 업데이트 2026-01 | 예제 있음 | MIT |
| [microsoft/graphrag](https://github.com/microsoft/graphrag) | 원조. 그룹별 요약으로 문서 전체를 묻는 질문에 강함. 등록 비용이 크고 **지금은 유지보수만 함**. [문서](https://microsoft.github.io/graphrag/), [논문](https://arxiv.org/abs/2404.16130) | LiteLLM을 통해 연결 | MIT |
| [HippoRAG](https://github.com/OSU-NLP-Group/HippoRAG) | 여러 문서를 이어 찾는 질문에 초점. 등록 비용이 비교적 적다고 소개. [논문](https://arxiv.org/abs/2405.14831) | OpenAI 호환 주소로 연결 | MIT |
| [graphiti](https://github.com/getzep/graphiti) | 시간에 따라 바뀌는 정보, AI 에이전트의 기억용 | 확인 안 함 | Apache-2.0 |
| [neo4j-graphrag-python](https://github.com/neo4j/neo4j-graphrag-python) | Neo4j를 쓸 때의 공식 라이브러리 | 지원 | 저장소에서 확인 |
| [llm-graph-builder](https://github.com/neo4j-labs/llm-graph-builder) | 문서를 올리면 그래프를 만들어 화면으로 보여 줌 | 확인 안 함 | Apache-2.0 |

**추천 순서**: nano-graphrag 코드로 원리 이해 → LightRAG로 실험

## 5. RagTest에 붙이는 방법

### 방법 A. LightRAG를 따로 실험 (추천)
Colab에서 LightRAG를 실행하고 이미 떠 있는 Ollama(`localhost:11434`)를 씁니다. 앱과 DB는 건드리지 않습니다.

1. `듄.txt`만 등록합니다. 저장은 기본값(파일)으로 충분합니다. 공식 문서도 기본 저장 방식은 소규모 시험용이라고 안내합니다.
2. 설정에서 확인할 것:
   - 답변 모델 `qwen2.5:7b`, 임베딩 `bge-m3`(1024차원)
   - `SUMMARY_LANGUAGE=Korean` (기본값은 English)
   - `OLLAMA_LLM_NUM_CTX`: Ollama 기본값(T4에서 4,096)으로는 부족함. 예시 설정은 32768
3. 같은 질문을 현재 RagTest와 LightRAG에 넣어 비교합니다.

LightRAG 서버는 기본 설정에서 **로그인 없이 모든 주소로 열립니다.** 인증을 설정하기 전에는 ngrok으로 공개하지 마세요.

### 방법 B. PostgreSQL에 직접 만들기
관계가 단순하면 테이블 두 개로 시작할 수 있습니다.
```sql
create table kg_entity   (id bigserial primary key, name text unique, type text, description text);
create table kg_relation (source_id bigint references kg_entity, target_id bigint references kg_entity,
                          relation text, chunk_id uuid);  -- 근거가 된 청크
```
Spring AI로 청크에서 관계를 뽑아 저장하고, 질문에 나온 개체에서 1~2단계 연결된 관계와 원문 청크를 프롬프트에 넣습니다. 자바로 직접 만들어 보며 배우기에 좋지만, 같은 대상의 다른 이름(`폴`, `폴 아트레이데스`)을 합치는 작업이 어렵습니다.

**Apache AGE는 쓸 수 없습니다.** PostgreSQL용 그래프 확장이지만, 우리 RDS에서 설치할 수 있는 확장 목록에 없었습니다. LightRAG를 PostgreSQL에 저장하려면 pgvector만 있으면 되는 `PGTableGraphStorage`를 고르세요.

### 방법 C. Neo4j
그래프를 화면으로 보고 복잡한 조회를 하기에 가장 좋습니다. 서버가 하나 더 필요합니다. EC2는 메모리가 908MB라 같이 띄우기 어렵습니다.

## 6. 주의할 점

- **등록이 오래 걸립니다.** 청크마다 LLM을 최소 한 번 부릅니다. 전체 140개보다 `듄.txt` 47개로 먼저 시간을 재 보세요.
- **작은 모델은 관계를 잘못 뽑을 수 있습니다.** `qwen2.5:7b`로 한국어 관계를 뽑은 결과는 반드시 눈으로 확인하세요. 추출이 틀리면 그 뒤도 모두 틀립니다.
- **Colab 세션이 끊기면 작업도 멈춥니다.** 결과 폴더를 드라이브에 저장하세요.

## 7. 실험 질문 예 (`듄.txt`)

| 질문 | 기대 |
|---|---|
| 스파이스가 뭐야? | 둘 다 답함 (그래프가 필요 없는 질문) |
| 폴과 관련된 인물을 관계와 함께 정리해줘 | 그래프 RAG가 유리 |
| 이 영화에 대한 평가를 전체적으로 정리해줘 | 그래프 RAG가 유리 |

그래프가 필요 없는 질문까지 나빠지지 않는지도 함께 보세요.
