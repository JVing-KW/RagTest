# Colab Ollama 연결 가이드

로컬 RagTest 앱이 Google Colab에서 돌고 있는 Ollama를 쓰도록 연결하는 방법입니다.

```
[로컬 Spring 앱] --HTTPS--> [ngrok 주소] --> [Colab의 Ollama :11434] --> [구글 드라이브의 모델 파일]
```

| 모델 | 역할 |
|---|---|
| `nomic-embed-text` | 문서와 질문을 768차원 벡터로 바꿈 (검색용) |
| `qwen3:4b` | 검색된 문서를 참고해 답변을 생성 |

두 모델 모두 구글 드라이브 `MyDrive/models/ollama`에 저장됩니다. 처음 한 번만 다운로드하고, 다음 세션부터는 드라이브에서 바로 불러옵니다.

## 빠른 시작

1. Colab에서 **파일 → 노트북 업로드**로 `colab/ollama_server.ipynb`를 엽니다.
2. **런타임 → 런타임 유형 변경 → T4 GPU**를 선택합니다.
3. 왼쪽 🔑(보안 비밀)에 `NGROK_AUTHTOKEN`을 추가합니다. 값은 ngrok.com에 무료 가입한 뒤 대시보드에서 복사한 Authtoken이고, 노트북 액세스를 켜야 합니다.
4. 셀을 위에서부터 차례로 실행합니다. 각 단계는 아래에 설명되어 있습니다.
5. 마지막에 출력된 주소를 로컬 `.env`에 넣습니다. 주소 끝에 `/`는 붙이지 마세요.
   ```
   OLLAMA_BASE_URL=https://xxxx.ngrok-free.app
   OLLAMA_CHAT_MODEL=qwen3:4b
   ```
6. 로컬 터미널에서 연결을 확인합니다. 두 모델이 목록에 나오면 정상입니다.
   ```bash
   curl https://xxxx.ngrok-free.app/api/tags
   ```
7. Spring 앱을 (재)시작합니다. `.env`는 앱이 시작할 때만 읽히므로, 주소를 바꿨다면 반드시 재시작해야 합니다.

## 단계별 설명

| 단계 | 하는 일 | 확인 방법 |
|---|---|---|
| 1. Ollama 설치 | Colab 리눅스에 Ollama 프로그램을 설치 | 에러 없이 끝나면 OK |
| 2. 드라이브 마운트 | 구글 드라이브를 연결하고 `MyDrive/models/ollama` 폴더를 준비 | `모델 저장 경로: ...` 출력 |
| 3. 서버 실행 | `OLLAMA_MODELS`를 드라이브 경로로 지정해 Ollama 서버를 백그라운드로 실행 (포트 11434) | `{"version":"..."}` 출력 |
| 4. 모델 준비 | 드라이브에 없는 모델만 다운로드. 이미 있으면 건너뜀 | `ollama list`에 두 모델 표시 |
| 5. ngrok 터널 | Colab 안의 11434 포트를 인터넷 주소로 노출. ngrok은 pyngrok이 자동으로 설치하므로 따로 설치할 필요 없음. 토큰이 없거나 연결이 실패하면 원인을 안내 | `https://...ngrok-free.app` 출력 |

## 주의할 점

- **세션이 끊기면 셀을 처음부터 다시 실행해야 합니다.** Colab은 약 90분 동안 사용하지 않거나, 최대 약 12시간이 지나면 세션이 끊깁니다. 모델은 드라이브에 남아 있어서 다시 받지 않지만, Ollama 설치와 서버 실행은 다시 해야 합니다. ngrok 주소도 새로 나오므로 `.env`를 바꾸고 Spring 앱을 재시작하세요.
- **드라이브 용량이 약 3GB 필요합니다.** `qwen3:4b`가 약 2.5GB, `nomic-embed-text`가 약 0.3GB입니다.
- **임베딩 모델은 바꾸지 마세요.** DB의 `vector_store`는 768차원(`nomic-embed-text`)으로 만들어져 있습니다. 바꾸려면 테이블을 다시 만들고 문서도 다시 넣어야 합니다.
- **답변 모델은 바꿔도 됩니다.** 노트북 4단계의 `MODELS` 목록과 `.env`의 `OLLAMA_CHAT_MODEL`을 같이 바꾸세요. 두 이름이 다르면 앱에서 `model not found` 에러가 납니다.
- **Qwen3는 답변 앞에 생각 과정을 출력할 수 있습니다.** 답변에 `<think>...</think>`가 섞여 나오거나 응답이 느리면 thinking 모드를 꺼야 합니다. 시스템 프롬프트에 `/no_think`를 넣거나 Ollama 요청에 `think: false`를 넘기면 됩니다.
- **transformers로 불러온 모델은 앱에서 쓸 수 없습니다.** 앱은 Ollama API로만 모델을 호출하므로, `AutoModelForCausalLM`으로 파이썬 메모리에 올린 모델에는 접근하지 못합니다. 모델은 반드시 Ollama로 관리하세요.
- **ngrok 주소는 공개 주소입니다.** 주소를 아는 사람은 누구나 Ollama를 쓸 수 있으니 공유하지 말고, 다 쓰면 `ngrok.kill()`로 닫으세요.
- **첫 질문은 느립니다.** 드라이브에서 모델을 읽어 GPU에 올리는 동안 수십 초가 걸리고, 이후 질문부터는 빨라집니다.
- **셀에서 `!ngrok ...`을 직접 실행하지 마세요.** 셀이 끝나지 않고 멈춥니다. 5단계 코드를 그대로 쓰세요.

- **Colab에서 GitHub로 저장할 때는 경로를 `colab/ollama_server.ipynb`로 지정하세요.** 기본값으로 저장하면 저장소 루트에 노트북이 하나 더 생깁니다.
