# 작업 기록

RagTest 프로젝트를 진행하면서 한 작업과 주고받은 질문·결정 사항을 정리한 문서입니다.

- 저장소: https://github.com/JVing-KW/RagTest
- 구성: Spring Boot 4.2 + Spring AI 2.1.0 / Ollama(Google Colab, ngrok으로 노출) / AWS RDS PostgreSQL + pgvector / Vue 3 + Vite 프론트엔드

---

## 2026-12-10 ~ 11: Colab Ollama 가이드 점검과 모델 변경

### 가이드 문서 점검 (`docs/colab-ollama.md`)
노트북, `application.properties`, `.env.example`과 대조한 결과 서로 어긋나는 내용은 없었고, 다음 보완 사항을 찾았다. 아래 "모델 저장 방식 변경" 작업 때 모두 반영했다.
- `.env`는 앱이 시작할 때만 읽히므로, ngrok 주소를 바꾸면 Spring 앱을 재시작해야 한다는 안내 추가
- `OLLAMA_BASE_URL` 끝에 `/`를 붙이지 말라는 안내 추가
- 모델 다운로드에 시간이 걸린다는 안내 추가

### Q&A
**Q. llama3.1 모델은 어디에 다운로드되나?**
로컬 Mac이 아니라 Colab 런타임(구글 서버의 VM) 안의 `/root/.ollama/models`에 받는다. 세션이 끊기면 VM과 함께 지워진다. 로컬 Spring 앱은 ngrok 주소로 요청만 보내고 모델을 갖고 있지 않다(`pull-model-strategy=never`).

**Q. 모델의 용도는?**
RAG에는 모델이 두 개 들어간다.

| 모델 | 역할 |
|---|---|
| `nomic-embed-text` | 문서와 질문을 768차원 벡터로 변환 (검색용). 바꾸면 DB를 다시 만들고 문서를 다시 넣어야 함 |
| 답변 모델 (`llama3.1` → 현재 `qwen3:4b`) | 검색된 문서를 참고해 답변 생성. 자유롭게 교체 가능 |

질문 처리 흐름: 질문 → 임베딩 → pgvector에서 비슷한 문서 검색 → 답변 모델이 문서를 참고해 답변 작성.

### 결정: 답변 모델을 `qwen3:4b`로, 모델 파일은 구글 드라이브에 저장
- 원래 Drive에 qwen3-4b HF 파일을 넣고 `transformers`(`AutoModelForCausalLM`)로 불러오고 있었다. 하지만 이렇게 하면 모델이 Colab의 파이썬 메모리에만 올라가고, **Ollama API로만 모델을 호출하는 앱에서는 쓸 수 없다.**
- 검토한 방법
  1. **Drive에 Ollama 모델 폴더 저장 (선택)**: `OLLAMA_MODELS=/content/drive/MyDrive/models/ollama`. 처음 한 번만 다운로드하고 다음 세션부터는 Drive에서 불러온다. 앱 코드는 바꾸지 않는다.
  2. 기존 HF 파일을 `ollama create`로 변환: 변환 시간이 길고, Ollama 버전에 따라 Qwen3 변환이 실패할 수 있다.
  3. transformers를 유지하고 vLLM 같은 OpenAI 호환 서버로 띄운 뒤 앱을 Spring AI OpenAI 스타터로 수정: 변경 범위가 가장 크다.
- "다운로드 대신 Drive에서 가져올 수 있나?" → 1번 방식이면 두 번째 세션부터 이미 Drive에서 가져온다. 다운로드는 처음 한 번뿐이라 현재 코드를 그대로 쓰기로 했다.

### 변경 내용 (커밋 `f9d43d0`, push 완료)
- `colab/ollama_server.ipynb`: 단계를 설치 → Drive 마운트 → 서버 실행(`OLLAMA_MODELS`=Drive) → 모델 준비(없을 때만 pull) → ngrok 순서로 정리
- `.env`, `.env.example`, `application.properties`: `OLLAMA_CHAT_MODEL` 기본값을 `llama3.1`에서 `qwen3:4b`로 변경
- `docs/colab-ollama.md`: 새 흐름에 맞게 다시 작성 (Drive 용량 약 3GB, 앱 재시작, Qwen3 thinking 주의, transformers 모델은 앱에서 쓸 수 없다는 설명)

### 주의: Qwen3 thinking 모드
Qwen3는 답변 앞에 `<think>...</think>`를 출력할 수 있다. 끄려면 시스템 프롬프트에 `/no_think`를 넣거나 Ollama 요청에 `think: false`를 넘긴다. Spring AI 2.1.0에 `ThinkOption` 클래스는 있지만 properties로 설정되는지는 확인하지 못해서 앱 설정은 바꾸지 않았다. 일단 프론트에서 `<think>` 부분을 따로 분리해 보여 준다.

### 기타
- 노트북은 이미 Ollama 설치부터 모델 다운로드까지 한 파일에 들어 있다. Drive에 넣으려면 Colab의 **파일 → 노트북 업로드**를 쓰거나, **GitHub 탭에서 `JVing-KW/RagTest`를 연 뒤 Drive에 사본 저장**을 한다. (이 Mac에서는 Drive에 직접 접근할 수단이 없음)

---

## 2026-12-11: Vue 프론트엔드

### 화면 (`frontend/`, Vue 3 + Vite)
- **문서 등록 패널**: 텍스트 붙여 넣기(`POST /api/documents`) 또는 `.txt`/`.md` 파일 업로드(`POST /api/documents/upload`). 등록 후 저장된 청크 수를 표시한다.
- **질문 패널**: 채팅 형태(`POST /api/chat`)
  - Enter 전송, Shift+Enter 줄바꿈 (한글 조합 중 Enter는 무시)
  - 답변 아래에 참고 문서 이름과 응답 시간 표시. 근거 문서가 없으면 "참고한 문서 없음" 표시
  - `<think>` 내용은 답변에서 빼고 "모델의 생각 과정 보기"로 접어서 표시

| 파일 | 내용 |
|---|---|
| `frontend/src/components/ChatPanel.vue` | 질문 화면 |
| `frontend/src/components/DocumentPanel.vue` | 문서 등록 |
| `frontend/src/api.js` | API 호출, `<think>` 분리 |
| `frontend/vite.config.js` | 개발 서버 `/api` → `localhost:8080` 프록시 |

### 결정: 백엔드와 따로 배포
나중에 서버에 따로 올릴 예정이다. 같은 저장소 안에 두되, 배포는 따로 할 수 있게 했다. 저장소 분리가 필요해지면 `git subtree split`으로 커밋 기록까지 옮길 수 있다.
- 프론트: `VITE_API_BASE_URL`로 백엔드 주소를 지정한다(`frontend/.env.example` 참고). 비어 있으면 같은 도메인의 `/api`를 호출한다.
- 백엔드: `CorsConfig.java`를 추가했다. `CORS_ALLOWED_ORIGINS`에 적힌 주소에서 오는 `/api/**` 요청을 허용한다(기본값 `http://localhost:5173`).

배포 방법:
- **도메인을 따로 쓸 때**: 프론트 `.env.production`에 `VITE_API_BASE_URL=https://api.example.com`을 넣고 빌드한다. 백엔드 `.env`에는 `CORS_ALLOWED_ORIGINS=https://rag.example.com`을 넣는다. 주소는 빌드할 때 코드에 들어가므로 바뀌면 다시 빌드해야 한다.
- **nginx로 한 도메인에 올릴 때**: `VITE_API_BASE_URL`을 비워 두고, nginx에서 `/api`를 백엔드로 넘긴다. CORS 설정은 필요 없다.

### 실행
```bash
./gradlew bootRun          # 백엔드 (프로젝트 루트)
cd frontend && npm run dev  # 프론트 → http://localhost:5173
```

---

프론트엔드와 CORS 변경, 이 문서를 커밋 `1d4019d`로 push했다.

---

## 2026-12-11: Colab 첫 실행 결과와 노트북 정리

### 첫 실행 결과 (Colab에서 GitHub로 저장된 노트북 출력 기준)
- Ollama 0.40.21 설치, Drive 마운트, 서버 실행: 정상
- 모델 준비: `qwen3:4b`(2.5GB)와 `nomic-embed-text:latest`(274MB)를 Drive에 다운로드 완료. 다음 세션부터는 다운로드 없이 넘어간다.
- ngrok: `Secret NGROK_AUTHTOKEN does not exist` 에러로 실패. 🔑(보안 비밀)에 `NGROK_AUTHTOKEN`을 추가하고 노트북 액세스를 켜야 한다.

### 노트북 정리
- Colab의 "GitHub에 저장"으로 저장소 루트에 `ollama_server.ipynb`가 따로 생겼다(`1a76412`). 이 파일을 삭제하고 `colab/ollama_server.ipynb` 하나만 남겼다.
- 루트 노트북에 다시 들어가 있던 transformers 모델 로딩 셀은 옮기지 않았다. 앱이 쓰지 않는 모델을 GPU에 한 번 더 올려 메모리만 차지하기 때문이다.
- 옮긴 것
  - Open in Colab 배지 (`colab/` 경로를 가리키도록 수정)
  - ngrok 셀 에러 처리: 토큰이 없을 때, 노트북 액세스가 꺼져 있을 때, 터널 연결이 실패했을 때를 구분해서 안내
- 앞으로 Colab에서 GitHub로 저장할 때는 경로를 `colab/ollama_server.ipynb`로 지정한다.

---

## 2026-12-11: end-to-end 연결 확인과 하이브리드 답변으로 변경

### 연결 확인
- Colab Ollama(ngrok) → Spring(8080) → 프론트(5173) 연결 확인 완료.
- 처음에 `/api/chat`이 500을 낸 원인: ngrok 주소가 `ERR_NGROK_8012`(502)를 돌려줬다. 터널은 살아 있지만 Colab의 `ollama serve`가 죽은 상태였다. Colab 셀을 다시 실행해서 해결했다. 주소는 바뀌지 않았다.

### 하이브리드 답변
- 기존에는 문서가 없으면 답하지 못했다. 시스템 프롬프트("컨텍스트에 있는 내용만 사용")와 `QuestionAnswerAdvisor` 기본 템플릿("not prior knowledge ... can't answer") 두 곳에서 막혀 있었다.
- `RagConfig`에서 둘 다 교체했다. 관련 문서가 있으면 문서를 근거로 답하고, 없으면 일반 지식으로 답하되 첫 줄에 `(등록된 문서에 없는 내용이라 일반 지식으로 답변합니다)`를 붙인다.
- 확인: "대한민국의 수도는 어디야?" → 위 안내 문구 + "서울입니다", `sources: []`.

---

## 2026-12-11: RAG 설정 문서 작성과 문서 등록 테스트

### RAG 설정 문서 (`docs/rag-config.md`, 커밋 `a7af704`)
RAG 설정, 파일 위치, 라이브러리를 한 문서에 모았다.
- 전체 구조와 문서 등록·질문 처리 흐름
- 파일 트리와 파일별 역할
- `build.gradle` 의존성 설명과 코드에서 쓰는 Spring AI 클래스 표
- `application.properties`와 `.env` 항목 설명
- `RagConfig`, `DocumentIngestionService`, `RagService`의 RAG 설정 값
- API 목록, 설정을 바꿀 때 주의할 점

### 연결 확인
| 대상 | 결과 |
|---|---|
| Colab Ollama (ngrok) | 정상. `/api/tags`에 `qwen3:4b`, `nomic-embed-text` 둘 다 있음 |
| AWS RDS (5432) | 포트 연결 정상 |
| 백엔드 (8080) | `/api/chat` HTTP 200 |
| 프론트 (5173) | 꺼져 있어서 `npm run dev`로 켬. `/api` 프록시도 정상 |

- 질문 본문 없이 `{}`만 보내면 백엔드가 500을 낸다. 빈 질문을 막는 처리가 없기 때문이다.
- "안녕? 한 줄로 답해줘"라고 물었더니 안내 문구 한 줄만 오고 실제 답이 없었다.

### 문서 등록 테스트: `듄.txt`
프론트에서 웹 문서를 복사한 `듄.txt`를 올렸다. 로컬에 `psql`이 없어서 임시 Python 가상환경에 `psycopg`를 설치해 `vector_store`를 직접 조회했다.
- **임베딩: 정상.** 47개 청크가 모두 768차원 벡터로 저장됐고, 빈 벡터는 없다.
- **검색: 정상.** "영화 듄(2021)의 상영 시간과 주연 배우는?"에 `sources: ["듄.txt"]`가 나왔다.
- **답변: 문서 내용을 쓰지 않음.** 문서를 찾아왔는데도 "등록된 문서에 없는 내용" 안내 문구를 붙였다. 상영 시간도 문서에 있는 155분이 아니라 159분이라고 틀리게 답했다.

추정 원인
1. `RAG_TEMPLATE`에서 질문(`{query}`)이 참고 자료보다 앞에 있어서, 작은 모델이 참고 자료를 건너뛰고 바로 답한다.
2. 웹 페이지를 그대로 붙여 넣어 "최근 변경 최근 토론…" 같은 메뉴 텍스트가 청크에 섞여 있다.
3. `qwen3:4b`(4B)가 지시를 잘 따르지 못한다.

### 결정
지금은 테스트 단계이고 나중에 답변 모델을 바꿀 예정이라, 프롬프트는 고치지 않고 그대로 둔다.

---

## 2026-12-11: ngrok 주소 정정, 개발 스펙 문서, EC2 배포 준비

### ngrok 주소는 바뀌지 않는다 (커밋 `2607e68`)
- 지금 주소가 `*.ngrok-free.dev` 형식이다. 이 형식은 ngrok이 무료 계정마다 하나씩 주는 **고정 dev 도메인**이다. 노트북에서 도메인을 지정하지 않아도 이 주소가 자동으로 쓰이고, Colab 셀을 다시 실행해도 주소가 그대로였다.
- 그래서 "Colab 세션마다 주소가 바뀌니 `.env`를 고치고 앱을 재시작하라"는 안내를 문서와 노트북에서 뺐다. 예시 주소도 `ngrok-free.app`에서 `ngrok-free.dev`로 바꿨다.
- 무료 플랜은 터널을 한 번에 하나만 열 수 있다는 주의 사항을 추가했다.
- 백엔드 Java 코드에는 ngrok을 쓰는 부분이 없다. ngrok은 노트북 5단계(`pyngrok`, `host_header="rewrite"`)에서만 다루고, 앱은 `OLLAMA_BASE_URL`로 주소만 받는다.

### 개발 스펙 문서 (`docs/dev-spec.md`, 커밋 `273daad`)
기술 스택과 버전(Java 21, Gradle 9.9.3, Boot 4.2.0, Spring AI 2.1.0, Vue 3.5.47, Vite 6.4.6 등), RAG 파라미터, DB, Colab, 환경 변수, 실행 순서, 알려진 문제를 정리했다.

### EC2 배포 준비 (`docs/deploy-ec2.md`, `deploy/`, 커밋 `a9a1fe1`)
- **백엔드**: `java -jar`로 실행하면 앱 안의 Tomcat 11이 같이 뜬다. Tomcat을 따로 설치하지 않는다. systemd가 이 명령을 대신 실행하고, 앱이 죽으면 다시 띄우고, 재부팅되면 자동으로 시작한다.
- **프론트**: `npm run build` 결과를 nginx가 서빙하고, `/api`는 nginx가 8080으로 넘긴다. 화면과 API가 같은 주소라서 CORS 설정이 필요 없다.
- `deploy/deploy.sh`: `--setup`, `--env`, `--backend`, `--frontend` 옵션. 백엔드를 배포한 뒤 서버에서 앱이 뜰 때까지 기다리고, 실패하면 로그를 보여 준다.
- EC2는 RDS와 같은 ap-southeast-2에 만들고, RDS 보안 그룹에 EC2 보안 그룹을 추가해야 한다.
- 실제 EC2에서는 아직 실행해 보지 않았다.

---

## 2026-12-12: 빌드 실패, CORS 오류, thinking 조사

### 빌드 실패: 테스트가 실제 RDS에 접속
- `./gradlew build`가 기본 테스트 `contextLoads()`에서 실패했다. 이 테스트는 앱 전체를 띄우면서 `.env`의 RDS에 접속하는데, 그때 RDS 연결이 타임아웃됐다(`Connect timed out`). 배포 스크립트가 쓰는 `bootJar`는 테스트를 돌리지 않아서 영향이 없었다.
- 수정
  - `RagTestApplicationTests`에 `@Tag("integration")`을 붙이고, `build.gradle`에서 이 태그를 기본으로 제외했다. `./gradlew test -Pintegration`으로 실행하면 포함된다.
  - DB와 Ollama 없이 도는 단위 테스트 `DocumentIngestionServiceTest`를 추가했다. 긴 문서가 여러 청크로 나뉘고 모두 `source`를 갖는지, 짧은 문서는 청크 1개인지 확인한다.
- 결과: `./gradlew build` 성공. RDS 연결이 돌아온 뒤 `-Pintegration`으로 3개 테스트 모두 통과.
- RDS 연결 끊김은 잠깐 뒤 저절로 풀렸다. 공인 IP는 그대로였다.

### 화면에서 질문하면 500
- 원인: 백엔드(8080)가 꺼져 있었다. RDS 연결이 끊겼을 때 같이 꺼진 것으로 보인다. Vite 프록시는 백엔드에 연결하지 못하면 500을 돌려준다.
- 백엔드를 다시 켜서 해결했다.

### CORS 오류
- 원인: 프론트가 5173이 아니라 **5174**에서 떠 있었는데, 백엔드는 `http://localhost:5173`만 허용했다. Vite 프록시를 거쳐도 브라우저의 `Origin` 헤더가 그대로 전달되어 403이 났다.
- 수정: `CorsConfig`에서 `allowedOrigins`를 `allowedOriginPatterns`로 바꾸고, 기본값을 `http://localhost:[*],http://127.0.0.1:[*]`로 바꿨다. 정확한 주소(`https://rag.example.com`)도 그대로 쓸 수 있다.
- 확인: 5174와 5173은 허용(200), 다른 도메인은 차단(403). 5174 화면 경로로 "듄의 감독은 누구야?" → "드니 빌뇌브", `sources: ["듄.txt"]`. 다만 응답에 약 148초가 걸렸다.

### thinking 조사: 지금 모델은 생각을 끌 수 없다
Ollama `/api/show`로 확인해 보니, Colab에 받아 둔 `qwen3:4b`는 thinking 전용 모델인 **Qwen3-4B-Thinking-2507**이었다. 같은 질문("17*23은? 숫자만")을 Ollama에 직접 보내 비교했다.

| `think` 값 | 결과 | 시간 |
|---|---|---|
| 지정 안 함 (지금 앱) | 생각 과정은 `thinking` 필드로 따로 오고 본문은 깔끔함 | 40.8초 |
| `true` | 위와 같음 | 19.9초 |
| `false` | 생각을 멈추지 않음. 영어로 된 생각 과정이 본문에 섞이고, 여는 태그 없이 `</think>`만 나온 뒤 답이 나옴 | 11.1초 |

- 지금 답변에 `<think>`가 안 보이는 건 Spring AI가 본문만 꺼내 쓰기 때문이다. 생각은 매번 하고 있어서 응답이 느리다.
- 이 모델에서 `false`로 끄면 오히려 본문이 망가지고, 여는 태그가 없어서 프론트의 `splitThinking()`으로도 걸러지지 않는다.
- Spring AI 2.1.0에서 thinking을 제어하는 방법 (jar에서 확인)
  - 설정: `spring.ai.ollama.chat.options.think-option=true|false|low|medium|high` (앱에서 직접 돌려 보지는 않음)
  - 코드: `OllamaChatOptions.builder().disableThinking()` / `enableThinking()` / `thinkLow()` 등
  - 프롬프트의 `/no_think`: 생각을 켜고 끌 수 있는 예전 Qwen3에서만 됨. Thinking-2507에는 효과 없음
- **결정**: 코드는 바꾸지 않는다. 답변 모델을 바꿀 때 thinking이 없는 Instruct 계열(예: Qwen3-4B-Instruct-2507)을 고른다.

---

## 2026-12-12: EC2 첫 배포

### 결과
**http://3.104.47.231** 에서 외부 접속이 된다. 화면, JS 파일, 질문 API 모두 HTTP 200.
- 외부에서 질문: "듄의 개봉 연도는?" → "2021년", `sources: ["듄.txt"]`, 약 30초. 앞에 "(등록된 문서에 없는 내용이라…)" 문구가 붙는 `qwen3:4b` 문제는 로컬과 같다.

### 서버
| 항목 | 값 |
|---|---|
| 리전 / 네트워크 | ap-southeast-2, RDS와 같은 VPC (RDS를 내부 IP 172.31.48.80으로 접속) |
| OS | **Ubuntu 26.04.1 LTS** (x86_64). 처음 예상한 Amazon Linux가 아니었다 |
| 사양 | 메모리 908MB + swap 2GB, 디스크 6.7GB |
| 퍼블릭 IP | `3.104.47.231` (탄력적 IP 아님 → 중지 후 시작하면 바뀜) |
| 접속 | 사용자 `ubuntu`, 키 `~/.ssh/ec2-ragtest.pem`, 별칭 `ssh ragtest` |
| 보안 그룹 | `launch-wizard-1` (22, 80), `ec2-rds-1` (RDS 연결용) |
| 설치 | OpenJDK 21.0.13, nginx 1.28, systemd 서비스 `ragtest` |

### 진행 과정
1. **키 페어 찾기**
   - 바탕화면의 `ragTest.pem`은 이 인스턴스의 키가 아니었다. `ec2-user`, `ubuntu`, `admin` 모두 `Permission denied (publickey)`. 이 파일은 `~/.ssh/ragtest.pem`으로 옮겨 두었다.
   - `~/Downloads/20261208KEY.pem` + 사용자 `ubuntu`로 접속에 성공했다. 이 키를 `~/.ssh/ec2-ragtest.pem`으로 옮기고 권한을 400으로 바꿨다. 권한이 644면 SSH가 키를 거부한다.
   - `~/.ssh/config`에 `Host ragtest`를 등록했다. `IdentitiesOnly yes`로 다른 키는 시도하지 않게 했다.
2. **배포 스크립트를 Ubuntu에서도 돌아가게 수정** (커밋 `9752c39`)
   - `setup-ec2.sh`: OS를 감지해서 Ubuntu는 `apt`로 `openjdk-21-jre-headless`, Amazon Linux는 `dnf`로 Corretto를 설치한다. Ubuntu에서는 nginx 기본 사이트(`sites-enabled/default`)를 끈다.
   - `ragtest.service`: `User=__APP_USER__`를 설치할 때 접속 사용자로 바꾼다. 1GB 서버에 맞춰 힙을 `-Xmx512m`으로 줄였다.
   - `deploy.env`: `EC2_USER=ubuntu`, `SSH_KEY=~/.ssh/ec2-ragtest.pem`
3. **`deploy/deploy.sh --setup`**: Java, nginx 설치, swap 2GB 생성, 서비스 등록
   - 출력에 `perl: warning: Setting locale failed`가 많이 나온다. Mac의 언어 설정이 SSH로 넘어가서 생기는 경고라 무시해도 된다.
4. **`--env`, 배포**: 백엔드는 9.5초 만에 시작했다. 서버 안에서 nginx → Spring → Colab 경로로 질문해서 "드니 빌뇌브" 답변을 확인했다.
5. **80 포트 열기**: 처음 두 번은 외부에서 접속되지 않았다. 서버 안에서 `tcpdump`로 보면 80번 요청이 한 건도 들어오지 않았다. 서버의 nginx는 `0.0.0.0:80`에서 대기 중이었고, ufw는 꺼져 있었고, iptables도 모두 허용이었다. 그래서 원인을 보안 그룹으로 좁혔다. 인바운드 규칙을 저장하자 바로 접속됐다.

### Q&A
**Q. Spring Boot는 톰캣이 알아서 실행하나?**
반대다. `java -jar`로 앱을 실행하면 앱 안에 들어 있는 Tomcat 11이 같이 뜬다. Tomcat을 따로 설치하지 않는다. systemd는 이 명령을 대신 실행하고, 앱이 죽으면 다시 띄우고, 재부팅되면 자동으로 시작한다.

**Q. Vue는 어떻게 배포하나? frontend 폴더를 다 올려야 하나?**
`npm run build`로 만든 `frontend/dist/`만 올린다. 백엔드의 jar에 해당한다. Vue 코드와 라이브러리가 JS 파일 하나로 합쳐지기 때문에 `src/`, `node_modules/`는 필요 없다. 서버에는 Node도 필요 없고, nginx가 파일을 그대로 내려준다.

**Q. 80 포트가 사용자가 들어오는 포트인가?**
맞다. 사용자는 80(나중에 HTTPS를 붙이면 443)만 쓴다. 8080은 nginx가 서버 안에서 Spring으로 넘길 때만 쓰므로 외부에 열지 않는다.

**Q. 한국에서만 접속되게 할 수 있나?**
보안 그룹은 IP 범위만 다룰 수 있고 규칙 수도 제한돼 있어서, 국가 단위로는 막을 수 없다. 검토한 방법은 세 가지다.
- nginx GeoIP2 + DB-IP 무료 DB: 무료
- CloudFront 지역 제한: 원본 응답 대기가 최대 60초라 LLM 답변이 끊길 수 있음
- ALB + WAF: 월 약 $20~25

모두 VPN으로 우회할 수 있다. **결정: 지금은 적용하지 않는다.**

### 주의
- `deploy.sh`는 `./gradlew clean bootJar`를 실행한다. 로컬에서 `bootRun`으로 백엔드를 띄워 둔 상태라면 `build/`가 지워진다.
- Colab이 꺼지면 서버의 질문 기능도 멈춘다. 화면은 계속 열린다.
- 80이 열려 있어서 주소를 아는 누구나 질문할 수 있다. 질문할 때마다 Colab GPU를 쓴다. HTTP라서 암호화도 되지 않는다.

---

## 2026-12-12: 질문 저장 기능

### DB 구조 확인
- 원래 RDS에는 `vector_store` 테이블 하나만 있었다 (552KB, `듄.txt` 47개 청크). 컬럼은 `id`(uuid), `content`(text, 평균 467자), `metadata`(json: `source`, `chunk_index`, `total_chunks`, `parent_document_id`), `embedding`(vector(768), HNSW 코사인 인덱스).
- 사용자 질문은 어디에도 저장되지 않았다. nginx 접근 로그에는 IP와 시간만 남고 질문 내용은 없다.
- 80을 연 직후부터 nginx 로그에 공유기 관리 페이지를 찾는 스캔 봇 요청(`/boaform/...`)이 들어오고 있다.

### 추가한 것
- **`chat_log` 테이블** (JPA 엔티티 `ChatLog`, `ddl-auto=update`로 자동 생성): `question`, `answer`, `sources`(text[]), `elapsed_ms`, `client_ip`, `error`, `created_at`
  - 실패한 질문도 `error`에 원인을 남긴다. 저장이 실패해도 사용자에게는 답변을 그대로 돌려준다.
  - IP는 nginx의 `X-Real-IP`를 쓴다. nginx가 이 헤더를 덮어쓰기 때문에 사용자가 가짜 값을 보내도 실제 IP가 저장된다 (서버에서 확인함).
- **조회 API `GET /api/chats`**: `X-Admin-Token` 헤더가 `.env`의 `ADMIN_TOKEN`과 같을 때만 응답한다. 토큰이 틀리면 401, `ADMIN_TOKEN`이 비어 있으면 404.
- **빈 질문은 400** (전에는 500)
- 화면 입력창 아래 안내 문구: "질문과 답변, 접속 IP는 서비스 개선을 위해 저장됩니다. 개인정보는 입력하지 마세요."

### 배포
`--env`로 `ADMIN_TOKEN`이 들어간 `.env`를 올린 뒤 전체 배포했다. 서버에서 빈 질문 400, 토큰 없는 조회 401, 질문 저장과 조회까지 확인했다.
- "듄의 촬영감독은?"에 "드니 빌뇌브"(실제로는 감독)라고 틀리게 답했다. 모델 문제로 보고 Instruct 모델로 바꾼 뒤 다시 확인한다.
- 커밋: `4193afa`(기능), `e99db33`(문서)

### 이후 정리
- **테스트 기록 삭제**: `chat_log`의 1번(가짜 IP `1.2.3.4`)과 2번을 지웠다. id만으로 지우지 않고 질문 내용까지 같은 행만 지웠다. 3번 "휴가는 며칠인가요?"는 사용자가 직접 한 질문이라 남겼다.
- **"새로 배포해줘" 요청**: 로컬 변경, 원격 커밋, 서버 jar와 프론트 빌드를 비교해 보니 서버가 이미 최신이었다(마지막 커밋은 문서만 바꿈). 그래서 다시 배포하지 않았다.
- **DB에 저장된 내용 조회**
  - `chat_log`: 사용자가 화면에서 한 질문 3건이 저장되고 있었다. "지금 참고하는 .txt가 몇 개야?" 같은 질문은 챗봇이 답할 수 없다. 챗봇은 질문과 비슷한 청크만 보고 전체 문서 목록은 모르기 때문이다.
  - `vector_store`: 문서 4개, 62청크 (`듄.txt` 47, `huggingface.txt` 8, `ollma.txt` 5, `pcn.txt` 2). 원문 그대로 다시 볼 수는 없고, 청크를 `chunk_index` 순서로 이어 붙이면 비슷해진다(50토큰씩 겹침).
  - **`듄.txt`만 이름이 NFD로 저장돼 있었다.** Mac 파일명이 그대로 들어간 것이다. SQL에서 `= '듄.txt'`로 찾으면 0건이 나온다. → 화면 개편 때 업로드 이름 NFC 정규화를 넣었다.
  - IntelliJ Database 도구에서 쓸 SQL(질문 기록, 문서 목록, 문서 내용)을 정리해 두었다.

### Docker / 쿠버네티스 검토
- 지금 구성(EC2 1대, 908MB)에서는 Docker Compose(웹 nginx 이미지 + 백엔드 이미지)까지가 적당하다. 쿠버네티스는 컨트롤 플레인 메모리와 비용(EKS는 월 약 $73) 때문에 과하다.
- 쿠버네티스는 Ollama를 Colab에서 GPU 서버로 옮길 때 검토한다. 그때도 DB는 RDS에 그대로 둔다.
- Docker를 쓸 경우 주의할 점: Mac(arm64)에서 빌드하면 EC2(x86_64)에서 `exec format error`가 나므로 `--platform linux/amd64`로 빌드해야 한다.
- **결정: 지금은 Docker를 쓰지 않는다.** jar + systemd + nginx를 유지한다.

---

## 2026-12-12: Open WebUI 스타일로 화면·기능 개편

### 참고한 것
바탕화면의 `open-webui-main`(Svelte + Python)을 읽고 화면 구성과 기능을 참고했다. 코드는 Svelte라서 가져다 쓸 수 없고, Vue로 새로 작성했다. Open WebUI 라이선스는 "Open WebUI" 이름과 로고를 바꾸거나 지우는 것을 제한하므로, **이름·로고·코드는 쓰지 않고** 레이아웃과 기능만 참고했다.

### 화면 (`frontend/`)
| 영역 | 내용 |
|---|---|
| 사이드바 | 새 채팅, 대화 검색(제목·내용), 날짜별 묶음(고정됨/오늘/어제/지난 7일/지난 30일/월별), 고정·이름 바꾸기(더블클릭)·삭제, 지식·질문 기록·설정 메뉴. Ctrl/Cmd+Shift+S로 열고 닫기. 좁은 화면에서는 덮개 형태 |
| 상단 | 모델 선택 (Colab Ollama 모델 목록, 임베딩 모델 제외) |
| 시작 화면 | "무엇을 도와드릴까요?", 가운데 입력창, 등록 문서로 만든 추천 질문 |
| 채팅 | 답변을 글자 단위로 표시(SSE), 중지, 마지막 답변 다시 생성, 내 질문 수정 후 다시 보내기, 복사(HTTP 환경 대비), 마크다운·코드 블록(복사 버튼), 생각 과정 접기, "일반 지식"/"문서 근거" 배지, 출처 칩(누르면 검색된 청크와 관련도), 응답 시간 |
| 입력창 | 자동 높이, Enter 전송, Shift+Enter 줄바꿈, 한글 조합 중 Enter 무시, + 버튼으로 문서 바로 등록 |
| 지식 | 문서 목록(청크 수, 글자 수, 등록 시각), 끌어다 놓기 업로드, 텍스트로 추가, 청크 보기, 삭제(관리자 토큰) |
| 질문 기록 | 서버 `chat_log` 목록, 펼치면 답변·출처·에러, 페이지 나누기 (관리자 토큰) |
| 설정 | 테마(라이트/다크/시스템), 생각 과정 표시, 모든 대화 지우기, 관리자 토큰 |

- **대화 목록은 브라우저 localStorage에 저장**한다. 로그인 기능이 없어서 서버에 대화를 두면 누구나 남의 대화를 볼 수 있기 때문이다. 서버에는 지금처럼 질문 한 건씩 `chat_log`로 남는다.
- 추가 라이브러리: `vue-router`, `marked`, `dompurify`. 모델 출력에 HTML이 섞일 수 있어서 DOMPurify로 정리한다.
- 기존 `ChatPanel.vue`, `DocumentPanel.vue`는 지웠다.

### 백엔드
- `POST /api/chat/stream` (SSE): `meta` → `sources` → `thinking`/`delta` 반복 → `done` 순서로 보낸다. 끊기면 받은 데까지 "사용자가 중지함"으로 기록한다.
- `/api/chat`, `/api/chat/stream`이 `model`과 `messages`(이전 대화)를 받는다. 최근 10턴까지 모델에 보낸다.
- **이어지는 질문의 문서 검색**: QuestionAnswerAdvisor는 이번 질문만으로 검색한다. 그래서 "그 회사 대표는?"이 `pcn.txt` 대신 `듄.txt`를 찾았다. 직전 질문을 붙여서 검색하게 바꾼 뒤에는 `pcn.txt`를 찾고 "송광헌"이라고 맞게 답했다.
- `GET /api/models`, `GET /api/documents`, `GET /api/documents/{id}`, `DELETE /api/documents/{id}`(관리자) 추가. 문서 API는 `DocumentController`로 옮겼고, 기존 등록 경로는 그대로다.
- `AdminAuth`: 관리자 토큰 확인을 한곳으로 모았다.
- `chat_log`에 `model` 컬럼을 추가했다(자동 추가). 실패하거나 중지된 요청도 받은 데까지의 답변을 남긴다.
- 업로드 문서 이름을 NFC로 정규화하고 `uploaded_at`을 기록한다. 기존 `듄.txt`는 NFD 그대로라 등록 시각이 비어 있다.
- `spring.mvc.async.request-timeout=300s`: Tomcat 기본 30초면 긴 스트리밍 답변이 끊긴다.
- nginx `/api/`에 `proxy_buffering off`를 추가했다. 이게 없으면 스트리밍이 끝날 때 한 번에 몰려 나온다. **서버에 반영하려면 `deploy/deploy.sh --setup`을 다시 실행해야 한다.**
- CORS에 DELETE를 허용했다.

### 그대로 둔 것
`application.properties`의 DB, pgvector, Ollama, RAG, CORS, `ADMIN_TOKEN` 설정, `.env` 구조, `VITE_API_BASE_URL`과 Vite `/api` 프록시, 배포 스크립트 사용법.

### 확인
- Vite에서 모든 모듈 컴파일, `npm run build` 성공. 단위 테스트와 통합 테스트 3개 통과.
- 실제 `api.js`의 스트림 파서로 Vite 프록시를 거쳐 테스트: 10.2초에 출처와 생각 과정이 시작되고, 21.1초에 답변이 시작되고, 22.3초에 완료. 중지(AbortError)하면 서버에 "사용자가 중지함"으로 기록됨.
- 브라우저 도구가 없어서 화면은 직접 보지 못했다.

### 배포
- nginx 설정이 바뀌어서 `deploy/deploy.sh --setup`을 다시 실행한 뒤 `deploy/deploy.sh`로 배포했다.
- 외부에서 확인: 화면 `/`와 `/knowledge`(새로고침해도 열림), 모델 목록, 문서 목록이 정상이다. "PCN은 어떤 사업을 해?"에 생각 과정이 2.3초, 답변이 28.3초에 시작했고 30초에 끝났다. nginx를 거쳐도 글자 단위로 나온다. `pcn.txt`를 근거로 맞게 답했다.
- 서버 메모리는 908MB 중 647MB를 쓰고, swap은 18MB를 쓴다.
- 문서 목록에 사용자가 새로 올린 `젠더_트러블_소제목별_정리.txt`가 있다.
- 커밋: `8a507e1`(백엔드), `a296703`(프론트엔드), `3828ae6`(nginx, 문서)

---

## 2026-12-12: 병원 홈페이지 문서화와 한국어 검색 품질 진단

### 문서 수집
- http://oracle-gj.com/ (오라클피부과 경기광주점, WordPress) 내용을 RAG용 텍스트로 정리했다. 결과 파일은 바탕화면의 `오라클피부과_경기광주점.txt`(658줄, 약 48KB)이고 저장소에는 넣지 않았다.
- `robots.txt`는 `/wp-admin/`만 막는다. `wp-sitemap.xml`의 24페이지(로그인 페이지 제외)를 1초 간격으로 받았다.
- **설명 대부분이 이미지 안의 글자였다.** 시술 페이지 11개는 HTML 글자가 0이었고, 나머지 페이지도 장비 소개 외의 설명은 이미지였다. OCR 도구가 없어서 이미지 약 140장을 직접 읽어 옮겼다. 병원 사진과 모든 시술 페이지에 똑같이 들어간 문구 이미지는 뺐다.
  - 투명 PNG를 JPEG로 바꾸면 흰 글자가 사라진다. macOS 기본 Swift(CoreGraphics)로 어두운 배경과 밝은 배경 두 가지에 얹어서 읽었다.
- 파일 구성: 병원 정보·진료시간·오시는 길, 대표원장 약력과 철학, 3가지 원칙, 장비 17가지, 시술 16가지(소요시간, 횟수, 마취, 회복·유지기간, 추천 대상, FAQ), 시술별 요약표.
- 섹션마다 `[오라클피부과 경기광주점] 시술명` 제목을 붙여 청크가 잘려도 맥락이 남게 했다. 비교표는 문장으로 풀었다.
- 가격은 홈페이지에 없다. 사마귀/티눈과 제모의 장비는 해당 페이지가 아니라 장비 소개 페이지의 KEY POINT를 근거로 "장비 소개 기준"이라고 표시했다.

### 업로드
- 로컬 백엔드는 끄고 EC2의 `/api/documents/upload`로 올렸다(같은 RDS를 씀).
- Colab이 꺼져 있어서 두 번 실패했다. 실패하면 임베딩 전에 끝나므로 일부만 저장된 데이터는 없었다.
  - `ERR_NGROK_3200`: 고정 도메인에 터널이 연결되지 않음 (ngrok 셀이 안 돌았거나 예전 세션)
  - `ERR_NGROK_8012`: 터널은 있지만 Ollama(11434)가 응답하지 않음 (`ollama serve`나 모델 받기 전)
- Colab을 다시 켠 뒤 성공: 49청크, 25,982자, 36초.

### 검색 품질 진단: `nomic-embed-text`는 한국어에 약하다
- "오라클피부과 경기광주점 수요일에도 진료해? 주차는 돼?"에 검색된 4개가 모두 `듄.txt`와 젠더 트러블 문서였고, "등록된 문서에 없는 내용"이라고 답했다(실제로는 수요일 휴무, 지하주차장).
- 같은 질문으로 오라클 청크 49개와 듄 청크 3개의 코사인 유사도를 직접 계산했다.
  - 무관한 `듄.txt` 청크가 1~3위(0.847~0.858)였다.
  - 정답인 진료시간 청크는 **52개 중 20위(0.788)**였다.
  - 한국어 문장은 내용과 상관없이 0.79~0.86에 몰린다. 문서가 늘수록 엉뚱한 문서가 걸린다.
- 대안: 다국어 임베딩 모델 `nomic-embed-text-v2-moe`(768차원, DB 구조 그대로) 또는 `bge-m3`(1024차원, `dimensions` 변경과 테이블 재생성 필요). 어느 쪽이든 기존 문서를 모두 다시 임베딩해야 한다. 바꾸기 전에 Colab에서 모델만 받아 같은 질문으로 순위를 비교해 볼 수 있다.
- **결정: 지금은 모델을 바꾸지 않는다.**
- `듄.txt`가 NFD로 저장돼 있어서 진단 스크립트의 이름 비교도 실패했다. 문서 이름을 비교할 때는 양쪽을 NFC로 맞춰야 한다.

---

## 2026-12-15: 임베딩 모델을 `bge-m3`로 교체하고 배포

### 비교 (DB 청크 140개, 정답 청크를 아는 질문 6개)
| 질문 | `nomic-embed-text` 정답 순위 | `bge-m3` 정답 순위 |
|---|---|---|
| 수요일 진료·주차 | 63 | 1 |
| 인모드 마취 | 91 | 2 |
| 발톱무좀 횟수 | 5 | 1 |
| 대표원장 대학교 | 110 | 2 |
| 다한증과 액취증 차이 | 90 | 1 |
| PCN 대표이사 | 1 | 1 |
| **상위 4개 안에 든 질문** | **1/6** | **6/6** |

### 변경
- 임베딩 `bge-m3`(1024차원), 답변 `qwen2.5:7b`. 벡터 테이블 이름(`VECTOR_TABLE`)과 유사도 임계값(`RAG_SIMILARITY_THRESHOLD`)을 환경 변수로 뺐다. `DocumentQueryService`도 같은 테이블 이름을 쓴다.
- 새 테이블 `vector_store_bge_m3`에 기존 청크 140개를 그대로 다시 임베딩해 넣었다(id, 내용, 메타데이터 동일). 기존 `vector_store`는 지우지 않았다.
- 유사도 임계값 0.5 → 0.4. 정답 청크 점수가 0.43까지 내려간다. 무관한 질문 9개의 1위 점수는 0.37~0.51이라 임계값만으로 완전히 나눌 수는 없다.
- Colab 노트북 정리: 중복 셀과 `ngrok.kill()` 셀 삭제, 단계별 확인과 모니터링 셀 추가, 모델이 드라이브에 있으면 쓰고 없으면 드라이브에 다운로드.

### Colab 연결 문제와 노트북 정리
- `bge-m3`를 받은 뒤에도 한동안 Colab에 연결되지 않았다. ngrok 오류 화면의 상세 내용(`dial tcp [::1]:11434: connect: connection refused`)으로 터널은 열렸지만 Ollama가 꺼진 상태임을 확인했다.
- 사용자가 올린 노트북의 실행 기록에서 찾은 원인 (추정 포함)
  - 마지막 셀이 `ngrok.kill()`이라 "모두 실행"을 누르면 터널이 바로 닫혔다.
  - `tail -f` 로그 셀이나 모니터링 셀을 중지하면 같은 프로세스 그룹의 Ollama도 함께 꺼진 것으로 보인다. → Ollama와 ngrok을 `start_new_session=True`로 띄워 분리했다.
  - 드라이브 마운트가 `Mountpoint must not already contain files`로 실패했는데 "드라이브 저장 성공"으로 출력됐다. 실제로는 임시 디스크에 받았을 수 있다. → 마운트 전에 같은 경로의 파일을 옮기고, 마운트됐는지 확인한 뒤에만 진행한다.
  - transformers로 Qwen을 불러오는 셀이 GPU 메모리만 차지했다. → 삭제했다.
- 노트북을 30셀에서 15셀로 줄였다. 단계마다 설치, 드라이브, Ollama, 모델(임베딩·답변 실제 실행), 외부 접속을 확인하고 실패하면 이유를 보여 주고 멈춘다. 마지막 셀은 요청·에러 로그를 실시간으로 보여 주고 10분마다 상태를 확인한다.
- 모델 준비: 드라이브의 매니페스트와 blob 파일 크기를 확인해 있으면 그대로 쓰고, 없으면 `ollama pull`로 드라이브에 받는다. Ollama 서버가 드라이브 경로(`OLLAMA_MODELS`)로 떠 있어서 따로 옮기지 않는다.
- 가짜 Ollama·ngrok으로 만든 모의 Colab 환경에서 전체 흐름, 셀 중지 후 Ollama 유지, Ollama가 꺼졌을 때 멈추는지를 확인했다. 실제 Colab에서도 모두 실행 후 연결을 확인했다.
- Ollama 설치 파일(약 1.7GB)을 드라이브에 저장하는 방식도 검토했지만, 시간이 크게 줄지 않고 드라이브 용량만 써서 매번 설치하기로 했다.

### 배포와 확인
- 처음에는 SSH(22)가 막혀 있었다. 보안 그룹의 22번 규칙이 IP로 제한돼 있어, 사용자가 현재 IP를 추가한 뒤 접속됐다.
- EC2에 `.env`, 백엔드, 프론트를 배포했다. 질문 6개 모두 정답 청크를 찾고 문서대로 답했다. 첫 질문은 모델을 불러오느라 첫 글자까지 135초, 이후는 1~2초.
- 테스트 문서로 업로드와 삭제를 확인했다(삭제는 관리자 토큰 필요, 없으면 401).
- "김치찌개 끓이는 법"처럼 문서에 없는 질문에는 출처 없이 답했지만, "일반 지식으로 답변합니다" 안내 문구를 빠뜨렸다.
- 되돌리기: 서버의 `/opt/ragtest/.env.bak-nomic`, `/opt/ragtest/app.jar.bak-nomic`을 원래 이름으로 복사하고 `sudo systemctl restart ragtest`. 이후에 올린 문서는 예전 테이블에 없다.

### 튜닝 준비
- `docs/rag-study/`에 튜닝 가이드와 그래프 RAG 정리를 추가했다.
- `scripts/rag-eval/`에 검색 평가 스크립트와 질문 16개를 추가했다. 가짜 서버로 채점 계산을, 실제 청크로 정답 문장을 확인했다. Colab이 꺼져 있어 질문 16개의 실제 점수는 아직 재지 않았다.
- 청크 140개 중 38개가 깨진 글자(`�`)로 시작하는 것을 발견했다. 청크를 겹쳐 자를 때 한글이 잘리는 것으로 보인다.

### 서버 주소 변경 (탄력적 IP)
- 탄력적 IP를 연결하는 과정에서 인스턴스를 다시 시작해 주소가 `3.104.47.231`에서 바뀌었다. 확정된 탄력적 IP는 **`52.62.163.34`**이다.
- 서버 안에서 메타데이터로 공인 IP와 인스턴스 ID(`i-0fbd1b452635f4445`)를 확인했고, SSH 호스트 키 지문이 이전과 같아서 같은 서버임을 확인했다.
- 처음 알려 준 `52.63.85.50`은 이 인스턴스에 연결되지 않았다(이 주소에서 콘솔에 "You do not have permission to access the specified resource"가 보였다고 함. 어느 화면의 메시지인지는 확인하지 못함). 쓰지 않는다면 해제해야 요금이 나가지 않는다.
- `~/.ssh/config`(`ragtest`)와 `deploy/deploy.env`(`EC2_HOST`)를 새 주소로 바꾸고 다시 배포했다. 화면, 지식 페이지, 문서 목록과 실제 질문 답변을 확인했다. 재부팅 뒤 첫 질문은 첫 글자까지 약 33초.
- `docs/deploy-ec2.md`의 주소를 바꿨다(커밋 `95297e5`).

### 문서 추가 (EC2 서버, 문서 8개·청크 160개)
| 문서 | 청크 | 비고 |
|---|---|---|
| `RagTest_포트폴리오.md` | 10 | 이 프로젝트를 정리한 소개 문서 |
| `20261215_Resume.txt` | 10 | 개인 이력서. PDF를 섹션별 텍스트로 옮김 |

- 서버는 `.txt`, `.md`만 받아서 PDF는 내용을 읽어 텍스트로 옮긴 뒤 올렸다.
- **문서 원문은 누구나 볼 수 있다.** 문서 목록과 청크 조회 API(`GET /api/documents`, `/api/documents/{id}`)에 관리자 토큰이 필요 없다. 그래서 이력서의 연락처, 주소, 생년·나이·성별, 연봉, 사진은 빼고 올렸다.
- 원본 PDF(`docs/20261215_Resume.PDF`)는 커밋 대기 상태였다. 커밋 대상에서 빼고 휴지통으로 옮겼으며, 커밋 기록에는 들어간 적이 없다.
- 잡코리아 이력서 편집 페이지는 로그인이 필요해서 직접 가져오지 못했다.
- 확인
  - "이기우는 어떤 자격증을 가지고 있어?"에는 이력서 청크만 검색됐고, 자격증 3개를 맞게 답했다.
  - "RagTest 프로젝트에서 한국어 검색 문제는 어떻게 해결했어?"에는 문제와 원인만 답하고, 결론(`bge-m3` 교체, 1/6 → 6/6)은 빠졌다. 결론이 든 청크가 상위 4개에 들지 못한 것으로 보인다. 튜닝할 때 평가 질문으로 쓰기 좋다.

### 커밋
- `5daf338`: `bge-m3` 교체, 노트북 정리, 문서 반영
- `67f239c`: 튜닝 가이드, 그래프 RAG 정리, 평가 스크립트
- `95297e5`: 배포 문서 주소 변경

---

## 2026-12-20 ~ 21: Claude 예비 모델, nginx 보호, 큰 문서 배치 서버(ragbatch), Mac에 임베딩 모델 설치

### Colab이 꺼졌을 때 Claude로 답변 (커밋 `6aab956`)
- Colab(ngrok)이 12-17부터 꺼져 있어 배포된 사이트가 답하지 못했다. 이때만 Claude API로 답하도록 했다.
- Colab이 꺼지면 질문 임베딩도 안 되므로 검색은 **키워드 검색**으로 대신한다. 질문에서 2글자 이상 낱말을 뽑고(조사·흔한 말 제거) 많이 포함된 청크부터 찾는다.
- `OllamaHealth`: `GET /api/tags`(3초 제한, 20초 캐시)로 상태를 확인한다. Colab이 다시 켜지면 20초 안에 원래 모델로 돌아간다.
- `ClaudeFallback`: 공식 Java SDK(`anthropic-java` 3.16.0), `claude-opus-5-5`, effort `medium`, 스트리밍, 거절 시 서버 측 fallback. 화면과 `chat_log`에 `claude-opus-5-5 (예비)`로 표시한다.
- 비용 보호: IP당 하루 20회, 전체 하루 200회(한국 시간 자정 초기화, 서버 재시작 시에도 초기화).
- 에이전트와 문서 등록은 Colab이 필요해서 꺼져 있으면 500 대신 503으로 이유를 알린다.
- 확인: Colab이 꺼진 상태에서 이력서·위브솔루션즈 인증 질문에 문서대로 답했다. 위브솔루션즈 질문은 벡터 검색에서 빗나갔던 질문인데 키워드 검색으로 찾았다.
- API 키는 `.env`(git 제외)와 서버 `.env`에만 넣었다. **키가 대화에 노출되어 새로 발급받기를 권했다.**

### nginx 보호 (커밋 `4d8c8da`)
- 스캐너는 IP를 계속 바꿔서 IP 하나씩 막는 것은 효과가 적다. 행동 패턴으로 거르기로 했다.
- `/boaform`, `/cgi-bin`, `wp-*`, `.php`·`.env`·`.git` 등은 응답 없이 연결을 끊는다(444). 실제 접속 기록에 들어온 경로를 기준으로 했다.
- IP당 요청 수 제한: 질문 API 분당 10회, 문서 등록·삭제 분당 6회, 그 밖의 API 초당 10회, 동시 연결 20개. 넘으면 429 JSON.
- `deploy/deploy.sh --nginx` 추가: 설정만 반영하고, `nginx -t`가 실패하면 이전 설정으로 되돌린다.
- 확인: 정상 화면·API 200, 스캐너 경로 6개 모두 연결 끊김, 빠른 질문 8번 중 7·8번째 429, 동시 60개 중 33개 429.

### 큰 문서 배치: 앱 안 → 별도 서버(ragbatch)로
- 요청: 문서가 3장 이상이면 임베딩·저장을 배치로. 장수 대신 **청크 수**로 판단하기로 했다. 실제 청크 평균이 약 600자라서 A4 1장(약 1,800자) ≈ 3청크, **3장 ≈ 9청크**를 기준으로 했다(`INGEST_BATCH_MIN_CHUNKS`).
- 처음에는 RagTest 안에 Spring Batch(6.1)로 만들었다가, 별도 프로젝트 **ragbatch**로 옮겼다. 결정 사항:
  - 전달: RDS 대기열 테이블 `ingest_request` (서버끼리 직접 호출하지 않음)
  - 저장소: 새 GitHub 저장소
  - 처리 시점: 정해진 시간에만 → **매일 저녁 9시**
- RagTest: 큰 문서는 원본을 저장하면서 대기열에 `PENDING`으로 넣고 바로 `QUEUED`로 응답한다. 임베딩이 필요 없어서 Colab이 꺼져 있어도 올릴 수 있다. 지식 화면에 대기열(상태, 진행 막대, "다시 대기열에" 버튼)을 보여 준다.
- ragbatch: 웹 서버 없는 Spring Boot 앱. 정해진 시간에 Ollama가 응답하면 `PENDING`을 가져가 청크 10개씩 임베딩·저장·커밋하고, 끝나면 이전 버전 청크를 지운다.
  - 실패해도 이전 버전 청크가 남아 검색은 계속된다. 다시 넣으면 마지막으로 커밋한 묶음 다음부터 이어 간다.
  - 청크 id를 (문서 이름, 버전, 순번)의 UUID로 고정해서 재시작·재업로드해도 중복되지 않는다(pgvector upsert).
  - 청크 규칙이 RagTest와 달라지면 안 되므로, RagTest 코드로 뽑은 기대값과 비교하는 테스트를 두었다. 분할할 때마다 바뀌는 `parent_document_id`는 비교에서 뺐다.
- 확인 (가짜 임베딩 서버 + 별도 테스트 테이블, 끝난 뒤 테스트 데이터 삭제)
  - Colab이 꺼진 상태에서 작은 문서는 503, 63청크 문서는 대기열 등록
  - 4번째 임베딩부터 실패 → 30/63 저장 후 `FAILED`(원인 표시) → 다시 넣기 → Ollama가 꺼진 실행은 미룸 → 켜진 실행에서 **나머지 33개만** 처리하고 완료
  - 앱 안 배치 단계에서: 서버 강제 종료 후 재시작해도 이어서 완료, 처리 중 같은 문서 재업로드는 409
- 시험 중 문제: 가짜 임베딩 서버가 청크 전송(chunked) 요청 본문을 읽지 못해 처음엔 실패했다. 앱이 아니라 가짜 서버 문제였다.

### 배치에 Colab이 필요한 이유와 Mac에 임베딩 모델 설치
- Q. 답변은 Claude가 하는데 배치가 왜 Colab과 관련 있나? → 배치가 하는 일은 답변이 아니라 **임베딩**이다. Claude API에는 임베딩 기능이 없고, 기존 443개 청크와 같은 `bge-m3`로 만든 벡터여야 검색이 된다.
- Q. 임베딩에도 LLM이 필요한가? → 아니다. 임베딩 모델(`bge-m3`, 약 1.2GB)은 LLM(`qwen2.5:7b`, 약 4.7GB)보다 훨씬 작고 GPU 없이 CPU로도 돈다. 다만 EC2(1GB)에는 올라가지 않는다.
- 그래서 **Mac에 Ollama와 `bge-m3`를 설치하고 ragbatch를 Mac에서 돌리기로** 했다.
  - 디스크 여유가 1.9GB뿐이라 `~/Library/Caches`와 npm 캐시를 지웠다(13GB 확보).
  - macOS 13(Ventura)에서는 최신 Ollama(macOS 14 이상)와 Homebrew 설치가 안 된다. GitHub 공식 릴리스 v0.5.7을 체크섬 확인 후 `~/.local/bin/ollama`에 설치했다. 터미널이 Rosetta로 돌고 있어 `arch -arm64`로 실행한다. M1 GPU(Metal)를 쓴다.
  - Mac에서 만든 벡터와 Colab에서 만든 기존 벡터의 코사인 유사도는 0.99997 이상이라 같은 모델로 봐도 된다. 다시 임베딩할 필요가 없다.
- ragbatch는 `deploy/install-mac.sh`로 Ollama와 함께 로그인할 때마다 자동으로 켜지게(launchd) 했다. Mac이 잠자기 상태이면 그 시각 실행은 건너뛴다(`deploy/run-now.sh`로 바로 처리 가능).

### 배포와 실제 확인, ragbatch 저장소
- RagTest `767c915`를 EC2에 배포했다(백업 `/opt/ragtest/app.jar.bak-20261221`). `ingest_request` 테이블은 서버가 켜질 때 만들어졌다.
- 실제 사이트에 17청크 시험 문서를 올림 → `PENDING` → Mac에서 `run-now.sh` → 39초 만에 `COMPLETED` 17/17 → 벡터 검색에서 시험 문서 청크가 상위 4개로 나오고 기존 문서 검색도 그대로. 확인 후 시험 문서와 배치 기록을 지웠다(실제 데이터 13개 문서·443청크 유지).
- Mac에서 ragbatch는 시작에 약 2분 걸린다(Java가 Intel용이라 Rosetta로 실행).
- ragbatch를 GitHub 새 저장소(`JVing-KW/ragbatch`, 공개)에 올렸다. `.env`(DB 비밀번호)는 올라가지 않은 것을 확인했다.

### 커밋 이메일을 GitHub noreply 주소로 변경
- 공개 저장소는 누구나 커밋 기록에서 작성자 이메일을 볼 수 있다. 기존 커밋에는 개인 이메일이 남아 있었다.
- 전역 git 설정(`git config --global user.email`)을 GitHub noreply 주소(`<ID>+JVing-KW@users.noreply.github.com`)로 바꿨다. 이 Mac의 모든 저장소(RagTest, ragbatch)에 적용되고, 작성자 이름은 그대로다.
- 이미 올라간 커밋은 기록을 다시 써야 바뀌므로 그대로 두었다.
- 권장: GitHub Settings → Emails에서 "Block command line pushes that expose my email"을 켜 두면 개인 이메일로 된 커밋은 푸시가 거부된다.

## 2026-12-21: 법령을 조문·항 단위로 자르고 개정 때 바뀐 조·항만 update
- 요청: 형법 같은 법령을 임베딩하고 싶다. 원본을 저장하고, 조문과 항을 식별키로 잡아서 법이 바뀌어도 insert 가 아니라 update 로 벡터 DB 에 저장.
- 출처: 국가법령정보센터(law.go.kr) 본문을 저장하거나 Open API(open.law.go.kr, 인증값 필요)로 받는다. 법령은 저작권 보호 대상이 아니다(저작권법 제7조).
- 구현 (RagTest `law/LawChunker`, ragbatch 에 같은 코드)
  - 항(①, ②…)마다 청크 하나, 항이 없으면 조문 전체. 호는 항에 포함. 삭제된 조문·부칙은 뺀다. 첫 줄에 법령 이름과 편·장·절
  - 청크 id = (문서 이름, `law`, `제4조의2 제1항`)의 UUID. 버전이 없어 개정돼도 같은 행이 수정된다(pgvector upsert)
  - 청크 텍스트 해시(`chunk_hash`)로 비교: 새 조·항 insert, 바뀐 조·항만 다시 임베딩해 update, 그대로인 조·항은 메타데이터만, 없어진 조문 delete
  - 원본은 `document_raw` 에 버전별로 (`doc_type=law` 추가). 바뀐 조·항이 9개 이상이면 ragbatch 대기열로
  - ragbatch 는 재시작하면 다시 비교한다. 읽은 개수로 건너뛰면 비교 대상이 줄어든 목록에서 남은 조·항을 놓치기 때문(테스트로 확인)
  - 지식 화면에 "법령으로 등록" 체크, API `type=law`, 응답에 추가·수정·삭제·그대로 개수
- 확인: 형식이 같은 가상 법령, 실제 RDS 의 별도 테스트 테이블, Mac `bge-m3` 로 v1(배치) → v2(항 1개 수정: 같은 id 행의 임베딩만 바뀜) → v3(수정·신설·삭제, 배치) → 같은 내용 재업로드(`UNCHANGED`), 검색에서 해당 항이 1위. 끝난 뒤 테스트 데이터 삭제
- 테스트: RagTest 37개, ragbatch 12개. 두 프로젝트가 같은 청크를 만드는지 지문(fingerprint) 값으로 비교
- 실제 형법은 아직 넣지 않았다
- 배포: RagTest `3a04268` EC2 배포(백업 `/opt/ragtest/app.jar.bak-20261221b`), ragbatch `f68020a` Mac 재설치
  - 재설치 때 `launchctl bootout` 직후 `bootstrap` 하면 "5: Input/output error" 로 등록이 실패했다. 이전 서비스가 다 내려갈 때까지 기다리도록 설치 스크립트를 고쳤다(`16c3e37`)

## 2026-12-21 ~ 22: 법제처 Open API 로 법령을 받아 오는 스크립트 (커밋 `03fea9a`)
- `scripts/fetch_law.py`: 법령 이름으로 현행 법령 검색(`lawSearch.do`) → 본문 JSON(`lawService.do`) → law.go.kr 본문과 같은 모양의 텍스트(부칙 제외)로 `law/<법령명>.txt` 저장 → `--upload` 로 RagTest 에 `type=law` 등록
  - JSON 을 바로 청크로 만들지 않고 텍스트로 바꾼 이유: 사람이 파일을 열어 확인할 수 있고, 이미 시험한 `LawChunker` 를 그대로 쓴다
  - `--dump` 로 API 원본을 남기고 `--from-json` 으로 API 호출 없이 다시 변환
- 가이드에는 응답 항목 이름만 있고 중첩 구조가 없다. 키 이름(조문단위, 조문내용, 항, 항내용, 호, 목, 기본정보 …)으로 찾고, 하나짜리는 객체·여러 개는 배열로 오는 경우를 모두 받게 했다
- **API 는 미리 등록한 서버 IP·도메인에서만 불린다.** 가이드 예제의 `OC=test` 로도 "사용자 정보 검증에 실패하였습니다"로 거절돼 실제 응답은 아직 못 봤다
- 확인: 가상 법령을 API 모양 응답으로 만들어 변환 → 기존 예제와 줄 단위로 같음(테스트 3개, `python3 scripts/test_fetch_law.py`). 한글 파일 이름 업로드는 별도 테스트 테이블에서 `CREATED` → 다시 올리면 `UNCHANGED`. 끝난 뒤 시험 데이터 삭제
- 인증값은 `.env` 의 `LAW_OC` (저장소에 올리지 않음). 받은 파일(`law/`)은 git 에서 제외

### 실제 형법 등록 (2026-12-22)
- 처음에는 인증값을 넣어도 거절됐다. 원인은 IP: EC2(`52.62.163.34`)는 등록돼 있어 통했고, Mac 공인 IP 는 등록 전이라 거절. 한 번은 EC2 를 거쳐 받았고(인증값은 호출할 때만 넘기고 서버에 저장하지 않음), Mac IP 등록이 반영된 뒤 Mac 에서 받은 것과 내용이 같았다
  - 집 인터넷 IP 는 바뀔 수 있다. 다시 "사용자 정보 검증에 실패" 가 나오면 새 IP 를 등록하거나 EC2 를 거쳐 받는다
  - 검색 응답의 상세 링크에 인증값이 그대로 들어 있어 검색 응답 파일은 지웠다 (본문 응답에는 없음)
- 실제 응답 구조는 예상과 같았다: `법령 > 조문 > 조문단위[] > 항[] > 호[]`, 편·장·절은 `조문여부=전문`. 스크립트 수정 없음
- 현행 형법(법령ID 001692, 2026. 10. 2. 시행, 법률 제22007호): 조문 402개 중 삭제 7개 제외 395개 → 항 315개 + 항 없는 조문 259개 = **청크 574개**. API 의 개수와 정확히 같고, 키 중복·건너뛴 항 번호 없음, 가장 긴 청크 479자
- 사이트에 법령으로 올림 → 배치 대기열 #5 → Mac 에서 `run-now.sh` → **116초** 만에 574/574 완료. 문서 14개, 청크 1,017개
- 검색 확인 (Mac `bge-m3` 로 질문 임베딩, 실제 벡터 테이블)
  - "존속살해는 어떤 처벌을 받아?" → 제250조 제2항 (0.662)
  - "정당방위가 인정되는 조건" → 제21조 제1항 (0.547)
  - "사기죄 처벌" → 제347조 제1항 (0.645)
  - 기존 문서("오라클피부과 수요일 진료 시간")도 그대로 1위
- 사이트 답변(모델)까지는 아직 확인하지 않았다

---

## 다음 할 일
1. RAG 튜닝 (`docs/rag-study/tuning.md` 순서대로): 질문 16개의 기준 점수 측정 → top-k·임계값 → 청크 자르기 개선(제목 분리, 깨진 글자)
2. 문서 조회 API(`GET /api/documents`, `/api/documents/{id}`)에도 관리자 토큰을 요구할지 결정. 지금은 누구나 원문을 볼 수 있어 개인정보가 든 문서를 올릴 수 없음
3. 모델을 바꿔도 문서 내용을 쓰지 않으면 `RAG_TEMPLATE`을 "참고 자료 → 질문" 순서로 바꾸기
4. AWS 콘솔에서 쓰지 않는 탄력적 IP(`52.63.85.50`)가 남아 있으면 해제
5. 도메인 연결 + HTTPS (Let's Encrypt, 443 열기)
6. 접근 제한 검토 (nginx Basic Auth 또는 GeoIP2)
7. 문서를 올리기 전에 웹 페이지의 메뉴 텍스트를 정리하는 방법 검토
8. 새 화면을 브라우저에서 확인 (사이드바, 다크 모드, 출처 칩, 지식 페이지).
9. 기존 `듄.txt`는 이름이 NFD로 저장돼 있어 등록 시각이 비어 있음. 필요하면 지우고 다시 올리기
10. 문서에 없는 질문에 안내 문구를 빠뜨리지 않게 하기 (검색 결과가 없으면 서버가 직접 붙이는 방법 검토)
11. `bge-m3`로 문제가 없으면 예전 `vector_store` 테이블, 서버 백업 파일, 노트북의 `nomic-embed-text` 정리
12. 대화에 노출된 Anthropic API 키를 새로 발급받아 로컬·서버 `.env` 교체
13. Colab이 켜졌을 때 실제 모델로 `/api/agent`와 문서 버전 업로드 확인
14. ragbatch 저녁 9시 자동 실행 확인 (실제 큰 문서를 올린 뒤 다음 날 `~/Library/Logs/ragbatch.log` 확인)
15. Colab이 꺼져도 질문 검색을 벡터로 하려면 질문 임베딩도 Colab 밖(임베딩 API 등)으로 옮기는 방안 검토
16. 형법이 개정되면 `python3 scripts/fetch_law.py 형법 --upload http://52.62.163.34` (바뀐 조·항만 대기열로)
17. 사이트에서 형법 질문으로 답변까지 확인 (Colab 이 켜졌을 때와 Claude 예비 모델일 때 모두). 예비 경로의 키워드 검색이 조문을 잘 찾는지도
