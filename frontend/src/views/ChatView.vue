<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { listDocuments, streamChat } from '../api'
import ChatMessage from '../components/ChatMessage.vue'
import Icon from '../components/Icon.vue'
import MessageInput from '../components/MessageInput.vue'
import ModelSelector from '../components/ModelSelector.vue'
import {
  createChat, endRun, getChat, running, startRun, stopRun, titleFrom, touch, uid,
} from '../stores/chats'
import { settings } from '../stores/settings'

defineProps({ sidebarOpen: Boolean })
const emit = defineEmits(['toggle-sidebar'])

const route = useRoute()
const router = useRouter()

const chat = computed(() => (route.params.id ? getChat(route.params.id) : null))
const busy = computed(() => !!chat.value && running.has(chat.value.id))
const input = ref(null)
const scroller = ref(null)
const stickToBottom = ref(true)
const sourceView = ref(null) // 출처 상세 모달

// 없는 대화 주소면 새 채팅으로
watch(() => route.params.id, (id) => {
  if (id && !getChat(id)) router.replace('/')
  stickToBottom.value = true
  scrollToBottom(false)
}, { immediate: true })

// 대화가 있으면 그 대화의 모델, 없으면 마지막으로 고른 모델
const selectedModel = computed({
  get: () => (chat.value ? chat.value.model ?? '' : settings.model),
  set: (v) => {
    settings.model = v
    if (chat.value) chat.value.model = v
  },
})

// ---------------------------------------------------------------- 시작 화면 추천 질문

const docs = ref([])
onMounted(async () => {
  try {
    docs.value = await listDocuments()
  } catch {
    docs.value = []
  }
})
const suggestions = computed(() => {
  const fromDocs = docs.value.slice(0, 3).map((d) => {
    const name = d.source.normalize('NFC').replace(/\.(txt|md)$/i, '')
    return { title: `${name} 요약`, prompt: `${name}의 핵심 내용을 요약해줘` }
  })
  return [...fromDocs, { title: '등록된 문서 활용법', prompt: '이 챗봇은 어떤 방식으로 답변을 만들어?' }].slice(0, 4)
})

// ---------------------------------------------------------------- 스크롤

function onScroll() {
  const el = scroller.value
  if (!el) return
  stickToBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

async function scrollToBottom(smooth = true) {
  await nextTick()
  scroller.value?.scrollTo({ top: scroller.value.scrollHeight, behavior: smooth ? 'smooth' : 'auto' })
}

// 답변이 들어오는 동안 맨 아래에 있으면 따라 내려간다
watch(
  () => {
    const last = chat.value?.messages.at(-1)
    return last ? `${chat.value.messages.length}:${last.content?.length}:${last.thinking?.length}` : ''
  },
  () => stickToBottom.value && scrollToBottom(false),
)

// ---------------------------------------------------------------- 보내기

async function send(text) {
  let c = chat.value
  if (!c) {
    c = createChat(settings.model)
    c.title = titleFrom(text)
    await router.push(`/c/${c.id}`)
  }
  c.messages.push({ id: uid(), role: 'user', content: text, createdAt: Date.now() })
  stickToBottom.value = true
  await run(c, text)
}

/** 마지막 사용자 질문에 대한 답변을 받아 대화 끝에 붙인다 */
async function run(c, question) {
  // 이번 질문 이전의 대화만 보낸다 (실패한 답변은 제외)
  const history = c.messages
    .slice(0, -1)
    .filter((x) => !x.error && x.content)
    .map((x) => ({ role: x.role, content: x.content }))

  const reply = {
    id: uid(), role: 'assistant', content: '', thinking: '', sources: [],
    model: c.model || '', streaming: true, createdAt: Date.now(),
  }
  c.messages.push(reply)
  const msg = c.messages.at(-1) // reactive
  touch(c)

  const controller = startRun(c.id)
  try {
    await streamChat(
      { question, model: c.model || undefined, messages: history },
      {
        onMeta: ({ model }) => (msg.model = model),
        onSources: (s) => (msg.sources = s),
        onThinking: (t) => (msg.thinking += t),
        onDelta: (t) => (msg.content += t),
        onDone: ({ elapsedMs }) => (msg.elapsedMs = elapsedMs),
        onError: (e) => (msg.error = `답변 생성 실패: ${e}`),
      },
      controller.signal,
    )
  } catch (e) {
    if (e.name === 'AbortError') msg.stopped = true
    else msg.error = `요청 실패: ${e.message}`
  } finally {
    msg.streaming = false
    endRun(c.id)
    touch(c)
  }
}

function stop() {
  if (chat.value) stopRun(chat.value.id)
}

/** 마지막 답변을 지우고 같은 질문으로 다시 받는다 */
function regenerate() {
  const c = chat.value
  if (!c || busy.value) return
  if (c.messages.at(-1)?.role === 'assistant') c.messages.pop()
  const q = c.messages.at(-1)
  if (q?.role === 'user') run(c, q.content)
}

/** 사용자 메시지를 고치면 그 뒤 대화를 지우고 다시 받는다 */
function editMessage(index, text) {
  const c = chat.value
  if (!c || busy.value) return
  c.messages.splice(index)
  c.messages.push({ id: uid(), role: 'user', content: text, createdAt: Date.now() })
  run(c, text)
}

function useSuggestion(s) {
  send(s.prompt)
}
</script>

<template>
  <div class="chat-view">
    <header class="topbar">
      <button v-if="!sidebarOpen" class="icon-btn" title="사이드바 열기 (Ctrl+Shift+S)" @click="emit('toggle-sidebar')">
        <Icon name="sidebar" />
      </button>
      <ModelSelector v-model="selectedModel" :disabled="busy" />
      <div class="topbar-spacer" />
      <button v-if="chat" class="icon-btn" title="새 채팅" @click="router.push('/')"><Icon name="edit" /></button>
    </header>

    <!-- 시작 화면 -->
    <div v-if="!chat || !chat.messages.length" class="welcome">
      <div class="welcome-inner">
        <div class="welcome-mark"><Icon name="sparkle" :size="26" /></div>
        <h1>무엇을 도와드릴까요?</h1>
        <p class="welcome-sub">등록된 문서 {{ docs.length }}개를 근거로 답변합니다. 관련 문서가 없으면 일반 지식으로 답하고 알려 드려요.</p>
        <MessageInput ref="input" :busy="busy" autofocus @send="send" @stop="stop" />
        <div class="suggestions">
          <button v-for="s in suggestions" :key="s.prompt" class="suggestion" @click="useSuggestion(s)">
            <strong>{{ s.title }}</strong>
            <span>{{ s.prompt }}</span>
          </button>
        </div>
        <p class="notice">질문과 답변, 접속 IP는 서비스 개선을 위해 저장됩니다. 개인정보는 입력하지 마세요.</p>
      </div>
    </div>

    <!-- 대화 -->
    <template v-else>
      <div ref="scroller" class="messages" @scroll="onScroll">
        <div class="messages-inner">
          <ChatMessage
            v-for="(m, i) in chat.messages"
            :key="m.id"
            :message="m"
            :last="i === chat.messages.length - 1"
            :busy="busy"
            @regenerate="regenerate"
            @edit="(t) => editMessage(i, t)"
            @open-sources="(g) => (sourceView = g)"
          />
        </div>
      </div>

      <div class="composer-wrap">
        <button v-if="!stickToBottom" class="to-bottom" title="맨 아래로" @click="stickToBottom = true; scrollToBottom()">
          <Icon name="chevronDown" :size="18" />
        </button>
        <MessageInput ref="input" :busy="busy" @send="send" @stop="stop" />
        <p class="notice">질문과 답변, 접속 IP는 서비스 개선을 위해 저장됩니다. 답변은 틀릴 수 있으니 중요한 내용은 확인하세요.</p>
      </div>
    </template>

    <!-- 출처 상세 -->
    <div v-if="sourceView" class="modal-backdrop" @click.self="sourceView = null">
      <div class="modal sources-modal" role="dialog" :aria-label="sourceView.source">
        <header class="modal-head">
          <h2><Icon name="file" :size="18" /> {{ sourceView.source }}</h2>
          <button class="icon-btn" title="닫기" @click="sourceView = null"><Icon name="close" /></button>
        </header>
        <div class="modal-body">
          <p class="hint">질문과 비슷해서 검색된 부분입니다. 관련도는 1에 가까울수록 높습니다.</p>
          <article v-for="(c, i) in sourceView.chunks" :key="i" class="chunk">
            <div class="chunk-head">
              <span>청크 #{{ c.chunkIndex ?? '?' }}</span>
              <span v-if="c.score != null" class="score">관련도 {{ c.score.toFixed(3) }}</span>
            </div>
            <pre>{{ c.content }}</pre>
          </article>
          <router-link
            v-if="sourceView.chunks[0]?.documentId"
            :to="`/knowledge?doc=${sourceView.chunks[0].documentId}`"
            class="btn ghost"
            @click="sourceView = null"
          >
            문서 전체 보기
          </router-link>
        </div>
      </div>
    </div>
  </div>
</template>
