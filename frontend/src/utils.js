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
