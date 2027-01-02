// 백엔드 주소. 비어 있으면 같은 도메인의 /api 를 호출한다 (개발 서버 프록시 또는 nginx 리버스 프록시).
// 백엔드를 다른 도메인에 올렸다면 빌드 전에 .env.production 에 VITE_API_BASE_URL 을 지정한다.
const BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/$/, '')

async function request(path, options = {}) {
  const res = await fetch(BASE_URL + path, options)
  if (!res.ok) {
    const text = await res.text().catch(() => '')
    const err = new Error(`${res.status} ${res.statusText}${text ? ` - ${text.slice(0, 300)}` : ''}`)
    err.status = res.status
    throw err
  }
  return res.json()
}

const json = (body) => ({
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
})

const adminHeaders = (token) => (token ? { 'X-Admin-Token': token } : {})

// ---------------------------------------------------------------- 질문

/** 한 번에 응답 → { answer, sources } */
export function ask(question, { model, messages } = {}) {
  return request('/api/chat', json({ question, model, messages }))
}

/**
 * 스트리밍 질문 (SSE). 이벤트가 올 때마다 handlers 를 호출한다.
 *   onMeta({model}), onSources([chunk]), onThinking(text), onDelta(text), onDone({elapsedMs}), onError(message)
 * signal 로 중지할 수 있다 (AbortController).
 */
export async function streamChat({ question, model, messages }, handlers, signal) {
  const res = await fetch(BASE_URL + '/api/chat/stream', { ...json({ question, model, messages }), signal })
  if (!res.ok || !res.body) {
    const text = await res.text().catch(() => '')
    throw new Error(`${res.status} ${res.statusText}${text ? ` - ${text.slice(0, 300)}` : ''}`)
  }

  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  const dispatch = (block) => {
    let event = 'message'
    const data = []
    for (const line of block.split('\n')) {
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''))
    }
    if (!data.length) return
    const payload = JSON.parse(data.join('\n'))
    switch (event) {
      case 'meta': handlers.onMeta?.(payload); break
      case 'sources': handlers.onSources?.(payload); break
      case 'thinking': handlers.onThinking?.(payload.text); break
      case 'delta': handlers.onDelta?.(payload.text); break
      case 'done': handlers.onDone?.(payload); break
      case 'error': handlers.onError?.(payload.message); break
    }
  }

  for (;;) {
    const { value, done } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n')
    let idx
    while ((idx = buffer.indexOf('\n\n')) !== -1) {
      dispatch(buffer.slice(0, idx))
      buffer = buffer.slice(idx + 2)
    }
  }
  if (buffer.trim()) dispatch(buffer)
}

// ---------------------------------------------------------------- 모델

/** → { default, models: [{name, size, parameterSize, family}], error? } */
export function listModels() {
  return request('/api/models')
}

// ---------------------------------------------------------------- 문서

/** → [{ id, source, chunks, chars, uploadedAt }] */
export function listDocuments() {
  return request('/api/documents')
}

/** → [{ id, index, content }] */
export function getDocument(id) {
  return request(`/api/documents/${encodeURIComponent(id)}`)
}

/** 텍스트 문서 등록 → { source, version, chunks, replacedChunks, status, law } (같은 이름은 바뀐 경우에만 새 버전)
 *  큰 문서와 이미 있는 문서의 교체는 관리자 토큰이 필요하다 (없거나 틀리면 401)
 *  type='law' 면 법령: 조문·항 단위로 자르고 개정본은 바뀐 조·항만 고친다 → law: { added, updated, unchanged, removed } */
export function addDocument(source, content, type, token) {
  const options = json({ source, content, type })
  return request('/api/documents', { ...options, headers: { ...options.headers, ...adminHeaders(token) } })
}

/** .txt / .md 파일 업로드 → { source, version, chunks, replacedChunks, status, jobId }
 *  큰 문서와 이미 있는 문서의 교체는 관리자 토큰이 필요하다. status=QUEUED 면 청크가 많아 배치 대기열(jobId)에 들어감 */
export function uploadDocument(file, type, token) {
  const form = new FormData()
  form.append('file', file)
  if (type) form.append('type', type)
  return request('/api/documents/upload', { method: 'POST', headers: adminHeaders(token), body: form })
}

/** 최근 배치 대기열 → [{ id, source, version, status, written, total, attempts, createdAt, startedAt, endedAt, error }]
 *  status: PENDING(대기) RUNNING(처리 중) COMPLETED FAILED CANCELED(새 버전으로 대체) */
export function listIngestJobs(limit = 10) {
  return request(`/api/documents/jobs?limit=${limit}`)
}

/** 실패한 작업을 다시 대기열에 넣는다 (다음 배치 때 이어서 처리) */
export function restartIngestJob(id) {
  return request(`/api/documents/jobs/${id}/restart`, { method: 'POST' })
}

/** 문서 삭제 (관리자 토큰 필요) → { id, deletedChunks } */
export function deleteDocument(id, token) {
  return request(`/api/documents/${encodeURIComponent(id)}`, { method: 'DELETE', headers: adminHeaders(token) })
}

// ---------------------------------------------------------------- 질문 기록 (관리자)

/** → { total, page, items: [...] } */
export function listChatLogs(token, page = 0, size = 20) {
  return request(`/api/chats?page=${page}&size=${size}`, { headers: adminHeaders(token) })
}

// ---------------------------------------------------------------- 유틸

/** Qwen3가 출력하는 <think>...</think>를 답변과 분리한다. (스트리밍은 thinking 이벤트로 따로 온다) */
export function splitThinking(text = '') {
  const match = text.match(/<think>([\s\S]*?)<\/think>/)
  if (!match) return { thinking: '', answer: text.trim() }
  return { thinking: match[1].trim(), answer: text.replace(match[0], '').trim() }
}
