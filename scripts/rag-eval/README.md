# RAG 검색 평가

질문마다 정답 청크가 몇 위로 검색되는지 잽니다. 튜닝 방법은 [docs/rag-study/tuning.md](../../docs/rag-study/tuning.md)를 보세요.

Node.js 20 이상과 실행 중인 백엔드, Colab Ollama가 필요합니다. Ollama 주소는 프로젝트 루트의 `.env`에서 읽습니다.

```bash
node scripts/rag-eval/eval.mjs --check                      # 질문 파일만 검사 (Colab 불필요)
node scripts/rag-eval/eval.mjs                              # 로컬 백엔드(8080)의 문서로 평가
node scripts/rag-eval/eval.mjs --api http://서버주소          # 배포된 서버의 문서로 평가
node scripts/rag-eval/eval.mjs --top-k 8 --threshold 0.35   # 값을 바꿔서 비교
node scripts/rag-eval/eval.mjs --answers                    # 실제 답변도 출력
```

- `--top-k`, `--threshold`는 이 스크립트의 계산에만 쓰입니다. `--answers`의 답변은 백엔드에 설정된 값으로 만들어지고, 질문 기록(`chat_log`)에도 남습니다.
- 청크 전체를 매번 다시 임베딩해 직접 비교합니다. 백엔드의 HNSW 근사 검색과는 결과가 조금 다를 수 있습니다.
- 다른 벡터 테이블을 평가하려면 백엔드를 그 테이블로 실행한 뒤 돌리세요.

## 질문 추가 (`questions.json`)

| 항목 | 설명 |
|---|---|
| `q` | 질문 |
| `expect` | 정답 청크에만 있는 문장. 문서에 없는 질문이면 `null` |
| `previous` | 이어지는 질문일 때 직전 질문 (선택) |

추가한 뒤 `--check`로 정답 문장이 청크 하나에만 있는지 확인하세요. 청크 크기를 바꾸면 문장이 잘릴 수 있으니 그때도 다시 확인합니다.
