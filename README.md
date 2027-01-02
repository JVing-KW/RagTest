  # RagTest — 한국어 문서 기반 RAG 챗봇

  등록한 문서를 근거로 답하는 한국어 RAG 챗봇입니다.
  LLM은 Google Colab 무료 GPU에서 실행하고, 웹 서비스는 AWS에 배포했습니다.

  🔗 **데모 url**: http://52.62.163.34 
  > LLM 서버(Colab)가 꺼져 있으면 답변이 나오지 않을 수 있습니다.

  ## 주요 기능
  - **문서 등록**: `.txt`, `.md` 파일을 올리면 청크로 나눈 뒤 임베딩해서 pgvector에 저장
  - **문서 기반 답변**: 질문과 비슷한 청크를 찾아 그 내용을 근거로 답변, 출처와 관련도 표시
  - **하이브리드 답변**: 관련 문서가 없으면 일반 지식으로 답하고 그 사실을 알림
  - **스트리밍**: SSE로 답변을 실시간 출력
  - **이어지는 질문**: 직전 질문을 검색에 반영해 대화 맥락 유지
  - **관리자 기능**: 문서 삭제·교체, 큰 문서 등록, 질문·답변 기록 조회 (토큰 인증)

  ## 기술 스택
  | 구분 | 사용 기술 |
  |---|---|
  | Backend | Java 21, Spring Boot 4.2, Spring AI 2.1, Spring Data JPA |
  | Frontend | Vue 3, Vite, Vue Router |
  | LLM | Ollama (Google Colab T4 GPU) + ngrok |
  | 모델 | 답변 `qwen2.5:7b`, 임베딩 `bge-m3` (1024차원) |
  | DB | AWS RDS PostgreSQL 18 + pgvector (HNSW, 코사인 거리) |
  | 배포 | AWS EC2 (Ubuntu), nginx, systemd, 배포 셸 스크립트 |

  ## 구조
  ```
  브라우저 (Vue) ──▶ nginx ──▶ Spring Boot ──▶ Ollama (Colab, ngrok)
                                 │
                                 └──▶ PostgreSQL + pgvector (RDS)
  ```

  ## 한국어 검색 개선
  처음에 쓴 임베딩 모델 `nomic-embed-text`는 한국어 질문에서 정답 청크를 잘 찾지 못했습니다.
  같은 문서와 질문으로 비교한 결과, 상위 4개 안에 정답이 들어온 질문 수는 다음과 같습니다.

  | 임베딩 모델 | 정답 포함 |
  |---|---|
  | nomic-embed-text (768차원) | 1 / 6 |
  | **bge-m3 (1024차원)** | **6 / 6** |

  그래서 `bge-m3`로 바꾸고, 새 벡터 테이블로 데이터를 옮겼습니다.
  기존 테이블은 되돌릴 때를 대비해 남겨 두었습니다.

  ## 실행 방법
  1. `colab/ollama_server.ipynb`를 Colab에서 실행해 Ollama 주소(ngrok)를 받습니다.
  2. `.env.example`을 `.env`로 복사하고 DB 정보와 Ollama 주소를 넣습니다.
  3. 백엔드와 프론트엔드를 실행합니다.
     ```bash
     ./gradlew bootRun
     cd frontend && npm install && npm run dev
     ```
  4. 배포는 `deploy/deploy.sh`를 사용합니다. 자세한 내용은 `docs/deploy-ec2.md`를 참고하세요.

  ## 문서
  - `docs/dev-spec.md` — 개발 명세
  - `docs/rag-config.md` — RAG 설정값
  - `docs/colab-ollama.md` — Colab Ollama 서버
  - `docs/deploy-ec2.md` — EC2 배포
  - `docs/rag-study/` — RAG 튜닝, 그래프 RAG 정리
  - `scripts/rag-eval/` — 검색 성능 평가 스크립트 (Hit@k, MRR)
