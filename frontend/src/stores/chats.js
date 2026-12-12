import { computed, reactive, watch } from 'vue'

// 대화 목록은 이 브라우저(localStorage)에만 저장된다. 서버에는 질문 한 건씩 chat_log 로 따로 기록된다.
const KEY = 'ragtest.chats'

/**
 * chat = { id, title, pinned, model, createdAt, updatedAt, messages: [message] }
 * message = { id, role: 'user'|'assistant', content, thinking?, sources?, elapsedMs?, error?, model?, createdAt }
 */
function load() {
  try {
    const list = JSON.parse(localStorage.getItem(KEY) || '[]')
    if (!Array.isArray(list)) return []
    // 답변을 받는 도중에 새로고침했다면 그 답변은 중지된 것으로 표시한다
    for (const c of list) {
      for (const m of c.messages ?? []) {
        if (m.streaming) {
          m.streaming = false
          m.stopped = true
        }
      }
    }
    return list
  } catch {
    return []
  }
}

const state = reactive({ chats: load() })

let saveTimer = null
watch(
  () => state.chats,
  () => {
    // 스트리밍 중에는 글자마다 바뀌므로 묶어서 저장한다
    clearTimeout(saveTimer)
    saveTimer = setTimeout(() => {
      try {
        localStorage.setItem(KEY, JSON.stringify(state.chats))
      } catch (e) {
        console.warn('대화 저장 실패 (저장 공간 부족일 수 있음)', e)
      }
    }, 300)
  },
  { deep: true },
)

export const uid = () =>
  crypto.randomUUID?.() ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`

export const chats = computed(() =>
  [...state.chats].sort((a, b) => (b.pinned - a.pinned) || (b.updatedAt - a.updatedAt)),
)

export function getChat(id) {
  return state.chats.find((c) => c.id === id) ?? null
}

export function createChat(model) {
  const now = Date.now()
  const chat = { id: uid(), title: '새 채팅', pinned: false, model, createdAt: now, updatedAt: now, messages: [] }
  state.chats.push(chat)
  return getChat(chat.id) // reactive proxy
}

export function touch(chat) {
  chat.updatedAt = Date.now()
}

export function renameChat(id, title) {
  const c = getChat(id)
  if (c && title.trim()) c.title = title.trim().slice(0, 100)
}

export function togglePin(id) {
  const c = getChat(id)
  if (c) c.pinned = !c.pinned
}

export function deleteChat(id) {
  const i = state.chats.findIndex((c) => c.id === id)
  if (i !== -1) state.chats.splice(i, 1)
}

export function deleteAllChats() {
  state.chats.splice(0)
}

/** 첫 질문으로 제목을 만든다 */
export function titleFrom(text) {
  const t = text.replace(/\s+/g, ' ').trim()
  return t.length > 40 ? `${t.slice(0, 40)}…` : t || '새 채팅'
}

/** 사이드바 날짜 묶음 */
export function groupLabel(ts, now = new Date()) {
  const d = new Date(ts)
  const startOfDay = (x) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime()
  const diffDays = Math.round((startOfDay(now) - startOfDay(d)) / 86400000)
  if (diffDays <= 0) return '오늘'
  if (diffDays === 1) return '어제'
  if (diffDays < 7) return '지난 7일'
  if (diffDays < 30) return '지난 30일'
  return `${d.getFullYear()}년 ${d.getMonth() + 1}월`
}

// ---------------------------------------------------------------- 진행 중인 답변

// 다른 대화로 옮겨 가도 답변은 계속 받는다. 돌아왔을 때 중지할 수 있도록 대화별 AbortController 를 둔다
const controllers = new Map()
export const running = reactive(new Set())

export function startRun(chatId) {
  const c = new AbortController()
  controllers.set(chatId, c)
  running.add(chatId)
  return c
}

export function endRun(chatId) {
  controllers.delete(chatId)
  running.delete(chatId)
}

export function stopRun(chatId) {
  controllers.get(chatId)?.abort()
}
