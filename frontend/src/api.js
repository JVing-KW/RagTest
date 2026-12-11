// 백엔드 주소. 비어 있으면 같은 도메인의 /api 를 호출한다 (개발 서버 프록시 또는 nginx 리버스 프록시).
// 백엔드를 다른 도메인에 올렸다면 빌드 전에 .env.production 에 VITE_API_BASE_URL 을 지정한다.
const BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/$/, '')

async function request(path, options) {
  const res = await fetch(BASE_URL + path, options)
  if (!res.ok) {
    const text = await res.text().catch(() => '')
    throw new Error(`${res.status} ${res.statusText}${text ? ` - ${text.slice(0, 300)}` : ''}`)
  }
  return res.json()
}

/** 질문 → { answer, sources } */
export function ask(question) {
  return request('/api/chat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ question }),
  })
}

/** 텍스트 문서 등록 → { source, chunks } */
export function addDocument(source, content) {
  return request('/api/documents', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ source, content }),
  })
}

/** .txt / .md 파일 업로드 → { source, chunks } */
export function uploadDocument(file) {
  const form = new FormData()
  form.append('file', file)
  return request('/api/documents/upload', { method: 'POST', body: form })
}

/** Qwen3가 출력하는 <think>...</think>를 답변과 분리한다. */
export function splitThinking(text = '') {
  const match = text.match(/<think>([\s\S]*?)<\/think>/)
  if (!match) return { thinking: '', answer: text.trim() }
  return { thinking: match[1].trim(), answer: text.replace(match[0], '').trim() }
}
