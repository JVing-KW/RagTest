# Colab Ollama 연결 가이드

로컬 RagTest 앱이 Google Colab에서 돌고 있는 Ollama를 쓰도록 연결하는 방법입니다.

```
[로컬 Spring 앱] --HTTPS--> [ngrok 주소] --> [Colab의 Ollama :11434]
```

## 빠른 시작

1. Colab에서 **파일 → 노트북 업로드**로 `colab/ollama_server.ipynb`를 엽니다.
2. **런타임 → 런타임 유형 변경 → T4 GPU**를 선택합니다.
3. 왼쪽 🔑(보안 비밀)에 `NGROK_AUTHTOKEN`을 추가합니다. 값은 ngrok.com에 무료 가입한 뒤 대시보드에서 복사한 Authtoken이고, 노트북 액세스를 켜야 합니다.
4. 셀을 위에서부터 차례로 실행합니다. 각 단계는 아래에 설명되어 있습니다.
5. 마지막에 출력된 주소를 로컬 `.env`에 넣습니다.
   ```
   OLLAMA_BASE_URL=https://xxxx.ngrok-free.app
   ```
6. 로컬 터미널에서 연결을 확인합니다. 두 모델이 목록에 나오면 정상입니다.
   ```bash
   curl https://xxxx.ngrok-free.app/api/tags
   ```

## 단계별 설명

| 단계 | 하는 일 | 확인 방법 |
|---|---|---|
| 1. Ollama 설치 | Colab 리눅스에 Ollama 프로그램을 설치 | 에러 없이 끝나면 OK |
| 2. 서버 실행 | Ollama 서버를 백그라운드로 실행 (포트 11434) | `{"version":"..."}` 출력 |
| 3. 모델 다운로드 | 임베딩 모델 `nomic-embed-text`와 답변 모델 `llama3.1`을 내려받음 | `success` 출력 |
| 4. ngrok 터널 | Colab 안의 11434 포트를 인터넷 주소로 노출. ngrok은 pyngrok이 자동으로 설치하므로 따로 설치할 필요 없음 | `https://...ngrok-free.app` 출력 |

## 주의할 점

- **세션이 끊기면 처음부터 다시 해야 합니다.** Colab은 약 90분 동안 사용하지 않거나, 최대 약 12시간이 지나면 세션이 끊깁니다. 다시 열면 1~4단계를 다시 실행하고, 새로 나온 ngrok 주소로 `.env`를 바꿔야 합니다.
- **임베딩 모델은 바꾸지 마세요.** DB의 `vector_store`는 768차원(`nomic-embed-text`)으로 만들어져 있습니다. 바꾸려면 테이블을 다시 만들고 문서도 다시 넣어야 합니다.
- **답변 모델은 바꿔도 됩니다.** 예를 들어 한국어를 더 잘하는 `qwen2.5:7b`로 바꿀 수 있습니다. 이때는 `.env`의 `OLLAMA_CHAT_MODEL`도 같이 바꾸세요.
- **ngrok 주소는 공개 주소입니다.** 주소를 아는 사람은 누구나 Ollama를 쓸 수 있으니 공유하지 말고, 다 쓰면 `ngrok.kill()`로 닫으세요.
- **첫 질문은 느립니다.** 모델을 GPU에 올리는 동안 수십 초가 걸리고, 이후 질문부터는 빨라집니다.
- **셀에서 `!ngrok ...`을 직접 실행하지 마세요.** 셀이 끝나지 않고 멈춥니다. 4단계 코드를 그대로 쓰세요.
