// RAG 검색 품질 평가. 사용법은 README.md 참고. DB 는 바꾸지 않는다.
import { readFileSync } from 'node:fs'
import { parseArgs } from 'node:util'

const here = (p) => new URL(p, import.meta.url)
const { values: opt } = parseArgs({
  options: {
    api: { type: 'string', default: 'http://localhost:8080' },
    model: { type: 'string' },
    'top-k': { type: 'string', default: '4' },
    threshold: { type: 'string', default: '0.4' },
    questions: { type: 'string' },
    check: { type: 'boolean', default: false },
    answers: { type: 'boolean', default: false },
  },
})
const topK = Number(opt['top-k'])
const threshold = Number(opt.threshold)
if (!Number.isInteger(topK) || topK < 1 || !(threshold >= 0 && threshold <= 1)) {
  throw new Error('--top-k 는 1 이상의 정수, --threshold 는 0~1 이어야 합니다')
}

const env = (() => {
  try {
    return Object.fromEntries(readFileSync(here('../../.env'), 'utf8').split('\n')
      .filter((l) => /^[A-Z_]+=/.test(l)).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).trim()]))
  } catch { return {} }
})()
const setting = (name) => process.env[name] || env[name]
const model = opt.model ?? setting('OLLAMA_EMBEDDING_MODEL') ?? 'bge-m3'

async function json(label, url, body) {
  const r = await fetch(url, body && {
    method: 'POST',
    headers: { 'content-type': 'application/json', 'ngrok-skip-browser-warning': '1' },
    body: JSON.stringify(body),
  })
  if (!r.ok) throw new Error(`${label} 실패: HTTP ${r.status} ${r.headers.get('ngrok-error-code') ?? ''}`)
  return r.json()
}

const cases = JSON.parse(readFileSync(opt.questions ?? here('questions.json'), 'utf8'))
const chunks = []
for (const d of await json('문서 목록', `${opt.api}/api/documents`)) {
  for (const c of await json('청크 조회', `${opt.api}/api/documents/${d.id}`)) {
    chunks.push({ name: `${d.source.normalize('NFC')}#${c.index}`, text: c.content })
  }
}
console.log(`청크 ${chunks.length}개, 질문 ${cases.length}개`)

// 정답 문장이 청크에 정확히 한 번 있어야 채점이 맞다 (겹침 구간이면 두 번 나올 수 있음)
let missing = 0
for (const c of cases.filter((c) => c.expect)) {
  const found = chunks.filter((ch) => ch.text.includes(c.expect))
  if (found.length === 0) missing++
  if (found.length !== 1) console.log(`주의: "${c.expect}" 가 청크 ${found.length}개에 있음 ${found.map((f) => f.name).join(', ')}`)
}
const broken = chunks.filter((c) => c.text.includes('�')).length
if (broken) console.log(`주의: 깨진 글자(�)가 있는 청크 ${broken}개`)
if (opt.check) {
  console.log(missing ? `정답 문장을 못 찾은 질문 ${missing}개` : '정답 문장을 모두 찾음')
  process.exit(missing ? 1 : 0)
}

const ollama = setting('OLLAMA_BASE_URL')
if (!ollama) throw new Error('OLLAMA_BASE_URL 이 없습니다 (.env 또는 환경 변수)')
async function embed(texts) {
  const out = []
  for (let i = 0; i < texts.length; i += 16) {
    out.push(...(await json('임베딩', `${ollama}/api/embed`, { model, input: texts.slice(i, i + 16) })).embeddings)
  }
  return out
}
const cosine = (a, b) => {
  let dot = 0, aa = 0, bb = 0
  for (let i = 0; i < a.length; i++) { dot += a[i] * b[i]; aa += a[i] ** 2; bb += b[i] ** 2 }
  return dot / Math.sqrt(aa * bb)
}
// RagService.withPreviousQuestion 과 같은 방식
const query = (c) => (c.previous ? `${c.q}\n\n(직전 질문: ${c.previous})` : c.q)

const chunkVectors = await embed(chunks.map((c) => c.text))
const queryVectors = await embed(cases.map(query))
console.log(`모델 ${model}, top-k ${topK}, 임계값 ${threshold}\n`)

let hits = 0, mrr = 0, total = 0, clean = 0, outside = 0
for (const [n, c] of cases.entries()) {
  const ranked = chunks.map((ch, i) => ({ ...ch, score: cosine(queryVectors[n], chunkVectors[i]) }))
    .sort((a, b) => b.score - a.score)
  const used = ranked.slice(0, topK).filter((r) => r.score >= threshold)
  if (c.expect) {
    total++
    const rank = ranked.findIndex((r) => r.text.includes(c.expect)) + 1
    const ok = rank > 0 && rank <= used.length
    if (ok) hits++
    if (rank) mrr += 1 / rank
    console.log(`${ok ? 'O' : 'X'} ${c.q}\n    정답 ${rank ? `${rank}위 ${ranked[rank - 1].score.toFixed(3)}` : '없음'}`)
  } else {
    outside++
    if (!used.length) clean++
    console.log(`${used.length ? 'X' : 'O'} [문서에 없는 질문] ${c.q}`)
  }
  console.log(`    사용 ${used.map((r) => `${r.name} ${r.score.toFixed(3)}`).join(', ') || `없음 (1위 ${ranked[0]?.score.toFixed(3)})`}`)
  if (opt.answers) {
    const messages = c.previous ? [{ role: 'user', content: c.previous }] : []
    const started = Date.now()
    const a = await json('답변', `${opt.api}/api/chat`, { question: c.q, messages })
    console.log(`    답변 (${((Date.now() - started) / 1000).toFixed(1)}초) ${a.answer.trim().replace(/\s*\n\s*/g, ' / ')}`)
  }
}
console.log(`\nHit@${topK} ${hits}/${total} | MRR ${(total ? mrr / total : 0).toFixed(2)} | 문서에 없는 질문을 거른 수 ${clean}/${outside}`)
