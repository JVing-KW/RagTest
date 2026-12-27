import { reactive } from 'vue'

/**
 * 클립보드 복사. navigator.clipboard 는 HTTPS 나 localhost 에서만 동작하므로
 * http://IP 로 접속한 경우를 위해 textarea 방식으로 한 번 더 시도한다.
 */
export async function copyText(text) {
  try {
    if (window.isSecureContext && navigator.clipboard) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // 아래 방식으로 재시도
  }
  const ta = document.createElement('textarea')
  ta.value = text
  ta.setAttribute('readonly', '')
  ta.style.position = 'fixed'
  ta.style.opacity = '0'
  document.body.appendChild(ta)
  ta.select()
  let ok = false
  try {
    ok = document.execCommand('copy')
  } finally {
    ta.remove()
  }
  return ok
}

// ---------------------------------------------------------------- 토스트 알림

export const toasts = reactive([])

export function toast(message, type = 'info') {
  const id = Math.random().toString(36).slice(2)
  toasts.push({ id, message, type })
  setTimeout(() => {
    const i = toasts.findIndex((t) => t.id === id)
    if (i !== -1) toasts.splice(i, 1)
  }, 3000)
}

/** 문서 등록 결과 안내 문구 ({ source, version, chunks, replacedChunks, status }) */
export function ingestMessage(res) {
  const name = `"${res.source}"`
  if (res.law) {
    const { added, updated, unchanged, removed } = res.law
    const changes = `조문·항 ${res.chunks}개 (추가 ${added} · 수정 ${updated} · 삭제 ${removed} · 그대로 ${unchanged})`
    switch (res.status) {
      case 'UNCHANGED':
        return `${name} 법령 내용이 같아 그대로 둡니다 (v${res.version}, 조문·항 ${res.chunks}개)`
      case 'QUEUED':
        return `${name} 법령 v${res.version}: 바뀐 조·항이 많아 배치 대기열 #${res.jobId}에 넣었습니다. ${changes}`
      default:
        return `${name} 법령 v${res.version} 반영: ${changes}`
    }
  }
  switch (res.status) {
    case 'UNCHANGED':
      return `${name} 내용이 같아 그대로 둡니다 (v${res.version}, ${res.chunks}개 청크)`
    case 'UPDATED':
      return `${name} 새 버전 v${res.version}으로 교체 (청크 ${res.replacedChunks}개 → ${res.chunks}개)`
    case 'QUEUED':
      return `${name} 청크 ${res.chunks}개로 커서 배치 대기열 #${res.jobId}에 넣었습니다. 배치 서버가 정해진 시간에 처리합니다`
    case 'RESTORED':
      return `${name} 청크를 다시 만들었습니다 (v${res.version}, ${res.chunks}개 청크)`
    default:
      return `${name} 등록 완료 (v${res.version ?? 1}, ${res.chunks}개 청크)`
  }
}

// ---------------------------------------------------------------- 형식

export function formatBytes(n) {
  if (n == null) return ''
  const units = ['B', 'KB', 'MB', 'GB']
  let i = 0
  while (n >= 1024 && i < units.length - 1) {
    n /= 1024
    i++
  }
  return `${n.toFixed(i ? 1 : 0)}${units[i]}`
}

export function formatDateTime(value) {
  if (!value) return '-'
  return new Date(value).toLocaleString('ko-KR', { dateStyle: 'short', timeStyle: 'short' })
}

// 백엔드 프롬프트(RagConfig)가 붙이게 하는 안내 문구
const GENERAL_NOTICE = '(등록된 문서에 없는 내용이라 일반 지식으로 답변합니다)'

/** 답변 앞부분에 안내 문구가 있으면 떼어 낸다. 모델이 제목이나 정답을 먼저 쓰고 그다음에 붙이기도 한다 */
export function splitGeneralNotice(content) {
  const text = content ?? ''
  const at = text.indexOf(GENERAL_NOTICE)
  if (at < 0 || at > 200) return { general: false, body: text }
  const before = text.slice(0, at).trimEnd()
  const after = text.slice(at + GENERAL_NOTICE.length).trimStart()
  return { general: true, body: before ? `${before}\n\n${after}` : after }
}
