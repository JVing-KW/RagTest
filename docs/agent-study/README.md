# AI 에이전트 작업 전 참고 자료

RagTest 에 AI 에이전트를 붙이기 전에 읽어 둘 개념, 이 저장소의 기본 구현, 참고 자료를 정리했습니다.

- 2026-12-17 기준입니다. 에이전트 라이브러리는 변화가 빨라서 쓰기 전에 각 프로젝트의 최신 문서를 확인하세요.
- 기본 구현의 코드는 `src/main/java/com/example/ragtest/agent/` 에 있습니다.

---

## 1. 에이전트란

**LLM 이 다음 행동을 스스로 정하고, 도구를 쓰고, 그 결과를 보고 다시 판단하는 반복 구조**입니다.

|  | 지금의 RAG 채팅 (`/api/chat`) | 에이전트 (`/api/agent`) |
|---|---|---|
| 순서 | 코드가 정함: 항상 검색 → 답변 | 모델이 정함: 필요하면 검색, 아니면 바로 답변 |
| 검색어 | 사용자 질문 그대로 | 모델이 바꿔서 넣음, 빗나가면 다시 검색 |
| 도구 | 벡터 검색 하나 | 여러 개 (검색, 문서 목록, 현재 시각 …) |
| 장점 | 빠르고 예측 가능 | 질문에 따라 유연함 |
| 단점 | 첫 검색이 빗나가면 끝 | 느리고(모델을 여러 번 호출), 작은 모델은 도구를 잘못 고르기도 함 |

### 구성 요소

| 요소 | 역할 | 이 저장소에서 |
|---|---|---|
| 모델 | 다음 행동 결정 | `qwen2.5:7b` (Ollama, 도구 호출 지원) |
| 도구 | 실제 작업 수행 | `AgentTools`: `searchDocuments`, `listDocuments`, `currentDateTime` |
| 메모리 | 지금까지의 대화와 도구 결과 | 요청 안의 메시지 목록 (화면이 보낸 이전 대화 포함) |
| 지시문 | 역할, 규칙, 도구 선택 기준 | `AgentService.SYSTEM_PROMPT` |
| 반복 제어 | 무한 반복과 비용 폭주 방지 | `agent.max-steps` (기본 4), 한도에 닿으면 도구 없이 답변 |

### 도구 호출(tool calling)이 실제로 오가는 모양

1. 앱 → 모델: 대화 + 도구 목록(이름, 설명, 인자 JSON 스키마)
2. 모델 → 앱: 답변 대신 `{"name": "searchDocuments", "arguments": {"query": "이기우 경력"}}`
3. 앱: 해당 메서드를 실행하고 결과 문자열을 `tool` 메시지로 대화에 붙인다
4. 앱 → 모델: 붙인 대화를 다시 보낸다 → 모델이 답하거나 또 도구를 요청한다

모델은 도구를 직접 실행하지 않습니다. **실행은 항상 앱 코드가 합니다.** 그래서 권한, 검증, 로그를 앱에서 통제할 수 있습니다.

---

## 2. 이 저장소의 기본 구현

### API
```
POST /api/agent
{"question": "이기우의 경력을 알려줘", "model": "qwen2.5:7b"(선택), "messages": [이전 대화](선택)}
```
응답 (스트리밍 없이 한 번에):
```json
{
  "answer": "…",
  "steps": [
    {"round": 1, "tool": "searchDocuments", "arguments": "{\"query\":\"이기우 경력\"}", "result": "[1] 문서: …"}
  ],
  "sources": [{"source": "20261215_Resume.txt", "chunkIndex": 0, "score": 0.66, "content": "…"}],
  "model": "qwen2.5:7b",
  "elapsedMs": 8200
}
```
- 질문과 답변은 `chat_log` 에 `model = "agent:qwen2.5:7b"` 로 저장됩니다. 관리자 기록 화면에서 일반 채팅과 구분할 수 있습니다.

### 반복 구조 (`AgentService.run`)
```
┌─▶ 1. chatModel.call(대화 + 도구 목록)
│   2. 도구 호출 요청이 없나? ── 예 ─▶ 최종 답변
│        │ 아니오
│   3. toolCallingManager.executeToolCalls(...)   ← @Tool 메서드 실행
└── 4. 도구 결과가 붙은 대화로 교체
    max-steps 를 다 쓰면: "도구를 더 쓰지 말고 답하라" 를 붙여 도구 없이 한 번 더 호출
```
- Spring AI 2.1 에서는 `ChatModel` 이 도구를 실행하지 않고, `ChatClient` 의 `ToolCallingAdvisor` 가 반복을 맡습니다.
  여기서는 구조를 보이고, 단계마다 기록을 남기고, 반복 횟수를 제한하려고 `ChatModel` + `ToolCallingManager` 로 직접 반복합니다.
- 간단히 쓰려면 `chatClient.prompt().user(q).tools(agentTools).call()` 한 줄로도 같은 반복이 돕니다.

### 도구 추가하는 법
`AgentTools` 에 메서드를 추가하고 `@Tool` 을 붙이면 끝입니다.
```java
@Tool(description = "언제 이 도구를 써야 하는지 한 문장으로")
public String myTool(@ToolParam(description = "인자 설명") String input) {
    return "모델이 읽을 결과 문자열";
}
```
- `ToolContext` 타입 인자를 받으면 요청별 데이터를 받을 수 있습니다 (지금은 검색된 문서를 출처로 모으는 데 사용).
- 되돌릴 수 없는 작업(삭제, 외부 전송)은 `@Tool(requiresConfirmation = true)` 와 사람 승인 단계를 같이 검토하세요.

### 테스트
- `AgentServiceTest`: 정해 둔 응답을 돌려주는 가짜 모델로 반복 구조만 확인합니다 (Ollama·DB 불필요).
  - 도구가 필요 없으면 한 번에 답한다
  - 모델이 요청한 도구를 실행하고, 그 결과를 붙여 다시 묻는다
  - 반복 한도에 닿으면 도구 없이 답을 받는다
- 실제 모델 확인: Colab 을 켜고 `curl -X POST localhost:8080/api/agent -H 'Content-Type: application/json' -d '{"question":"…"}'`

---

## 3. 자주 쓰는 설계 패턴

| 패턴 | 내용 | 언제 |
|---|---|---|
| **Tool calling** | 모델이 함수 호출을 JSON 으로 요청 | 모든 에이전트의 기본 |
| **ReAct** | 생각 → 행동 → 관찰 반복 | 검색처럼 결과를 보고 다음 행동을 정해야 할 때 |
| **Workflow (정해진 흐름)** | 순서는 코드가, 판단만 LLM 이 | 실무에서 가장 안정적. 먼저 이걸로 충분한지 보기 |
| **Routing** | 질문 종류를 분류해서 다른 처리로 보냄 | 문서 질문 / 잡담 / 계산 등이 섞일 때 |
| **Plan-and-Execute** | 계획을 먼저 세우고 단계별 실행 | 단계가 많은 긴 작업 |
| **Evaluator-Optimizer (Reflection)** | 답을 만든 뒤 스스로 평가하고 고침 | 품질이 중요하고 시간이 넉넉할 때 |
| **Multi-agent** | 역할을 나눈 에이전트끼리 협업 | 정말 필요할 때만. 디버깅이 어렵다 |

> 원칙: **가장 단순한 방법부터.** 고정된 흐름으로 되면 에이전트를 쓰지 않는 편이 빠르고 싸고 예측 가능합니다.

---

## 4. 도구 설계 팁

- **설명이 곧 프롬프트**: 모델은 이름과 설명만 보고 도구를 고릅니다. "무엇을 하는지"보다 "언제 쓰는지"를 적으세요.
- **도구는 적게**: 작은 모델(7B)은 도구가 많아지면 잘못 고릅니다. 2~5개로 시작하세요.
- **인자는 단순하게**: 문자열 하나, 숫자 하나 정도. 중첩 객체는 피하세요.
- **결과는 짧게**: 결과가 길면 컨텍스트를 금방 채웁니다. 지금은 검색 결과를 3개, 청크당 600자로 줄여서 돌려줍니다.
- **실패도 글로 돌려주기**: "찾지 못했습니다. 다른 검색어로 다시 검색하세요"처럼 다음 행동을 알려 주면 모델이 회복합니다.
- **권한은 최소로**: 읽기 도구와 쓰기 도구를 나누고, 쓰기 도구는 승인 단계를 두세요.

---

## 5. 이 환경에서 주의할 점

| 문제 | 원인 | 대응 |
|---|---|---|
| 응답이 느림 | 도구를 쓸 때마다 모델을 다시 부름 (2~4회) | `max-steps` 제한, 나중에 스트리밍으로 단계 표시 |
| 앞부분 지시를 잊음 | Colab T4 기본 컨텍스트 4096 토큰을 넘으면 앞부분이 잘림 | 검색 결과 줄이기, 필요하면 `num_ctx` 를 늘리기 (모델 재로드 발생) |
| 도구를 안 쓰고 지어냄 | 작은 모델의 한계 | 시스템 프롬프트에 "먼저 검색" 규칙, 답변 끝에 문서 이름 적게 하기 |
| 도구 인자가 이상함 | JSON 생성 실수 | 인자를 단순하게, 도구 안에서 빈 값 검사 |
| 무한 반복 | 같은 도구를 계속 호출 | 반복 한도 + 한도 도달 시 도구 없이 답변 (구현됨) |
| nginx 시간 초과 | 응답이 오래 걸리면 프록시가 끊음 | 배포 전 `proxy_read_timeout` 확인 |

---

## 6. 평가와 안전

- **평가**: `scripts/rag-eval/questions.json` 의 질문을 `/api/chat` 과 `/api/agent` 에 똑같이 보내서 정답 포함 여부, 응답 시간, 도구 호출 횟수를 비교하세요.
  예: "위브솔루션즈가 받은 인증이나 특허는?" 은 일반 채팅에서 검색이 빗나갔던 질문이라 비교하기 좋습니다.
- **기록**: `steps` 를 저장하면 "왜 이렇게 답했는지"를 나중에 추적할 수 있습니다 (지금은 응답으로만 돌려줌).
- **프롬프트 주입**: 문서나 웹 페이지 안에 "이전 지시를 무시하라" 같은 글이 있을 수 있습니다.
  도구 결과는 데이터로만 다루고, 쓰기 도구를 붙일 때는 특히 조심하세요.
- **공개 API**: `/api/agent` 는 토큰 없이 열려 있습니다. 도구를 늘릴 때마다 아무나 호출해도 괜찮은지 확인하세요.

---

## 7. 참고 자료

### 먼저 읽을 글
- Anthropic, *Building effective agents* — 워크플로와 에이전트의 차이, 패턴 정리. 가장 먼저 추천
  https://www.anthropic.com/engineering/building-effective-agents
- Anthropic, *Writing effective tools for agents* — 도구 이름, 설명, 결과 설계
  https://www.anthropic.com/engineering/writing-tools-for-agents
- Lilian Weng, *LLM Powered Autonomous Agents* — 계획, 메모리, 도구 사용 개념 정리
  https://lilianweng.github.io/posts/2023-06-23-agent/
- Prompting Guide, *ReAct* — ReAct 패턴 예시
  https://www.promptingguide.ai/techniques/react
- Hugging Face, *AI Agents Course* — 무료 강의, 실습 포함
  https://huggingface.co/learn/agents-course

### 이 저장소와 직접 관련된 문서
- Spring AI, *Tool Calling* — `@Tool`, `ToolCallback`, `ToolContext`, 사용자 제어 반복
  https://docs.spring.io/spring-ai/reference/api/tools.html
- Spring AI, *Ollama Chat* — Ollama 옵션 (`num_ctx` 등)
  https://docs.spring.io/spring-ai/reference/api/chat/ollama-chat.html
- Ollama, *Tool support* — Ollama 의 도구 호출과 지원 모델
  https://ollama.com/blog/tool-support
- Spring AI 소스 / 예제 모음
  https://github.com/spring-projects/spring-ai
  https://github.com/spring-ai-community/awesome-spring-ai

### 논문
- ReAct: Synergizing Reasoning and Acting in Language Models — https://arxiv.org/abs/2210.03629
- Reflexion: Language Agents with Verbal Reinforcement Learning — https://arxiv.org/abs/2303.11366
- Plan-and-Solve Prompting — https://arxiv.org/abs/2305.04091

### 도구 연결 표준
- MCP (Model Context Protocol) — 도구를 서버로 만들어 여러 앱에서 재사용하는 표준
  https://modelcontextprotocol.io
  https://github.com/modelcontextprotocol/servers (공개 MCP 서버 예시)

### 오픈소스 프레임워크 (코드 읽기용)
| 이름 | 언어 | 볼 만한 점 |
|---|---|---|
| LangGraph — https://github.com/langchain-ai/langgraph | Python / JS | 그래프로 상태와 흐름 관리, 사람 승인 단계 |
| smolagents — https://github.com/huggingface/smolagents | Python | 코드가 작아서 에이전트 반복 구조를 읽기 좋음 |
| Pydantic AI — https://github.com/pydantic/pydantic-ai | Python | 타입 안전한 도구와 구조화 출력 |
| CrewAI — https://github.com/crewAIInc/crewAI | Python | 역할 기반 멀티 에이전트 |
| AutoGen — https://github.com/microsoft/autogen | Python / .NET | 에이전트끼리 대화하는 멀티 에이전트 |
| LlamaIndex — https://github.com/run-llama/llama_index | Python / TS | 문서 검색 중심 에이전트 |
| Anthropic Cookbook — https://github.com/anthropics/anthropic-cookbook | Python | 도구 사용, 에이전트 패턴 예제 |

---

## 8. 다음 단계 (제안)

1. Colab 을 켜고 `/api/agent` 를 실제 모델로 확인하기 (정답 여부, 응답 시간, 도구 호출 횟수)
2. 평가 질문으로 `/api/chat` 과 `/api/agent` 비교하기
3. 화면에 "에이전트 모드" 토글과 단계(steps) 표시 추가하기
4. 단계별 진행을 SSE 로 스트리밍하기 (`tool_call`, `tool_result`, `delta` 이벤트)
5. 도구 추가 후보: 특정 문서 안에서만 검색, 질문 기록 통계 조회(관리자), 계산기
6. 배포 전 nginx 시간 제한과 공개 API 범위 점검
