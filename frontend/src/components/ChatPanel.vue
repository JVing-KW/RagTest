<script setup>
import { nextTick, ref } from 'vue'
import { ask, splitThinking } from '../api'

const messages = ref([])
const question = ref('')
const loading = ref(false)
const listEl = ref(null)

async function scrollToBottom() {
  await nextTick()
  listEl.value?.scrollTo({ top: listEl.value.scrollHeight, behavior: 'smooth' })
}

async function send() {
  const q = question.value.trim()
  if (!q || loading.value) return

  messages.value.push({ role: 'user', text: q })
  question.value = ''
  loading.value = true
  scrollToBottom()

  const started = performance.now()
  try {
    const res = await ask(q)
    const { thinking, answer } = splitThinking(res.answer)
    messages.value.push({
      role: 'assistant',
      text: answer || '(빈 답변)',
      thinking,
      sources: res.sources ?? [],
      seconds: ((performance.now() - started) / 1000).toFixed(1),
    })
  } catch (e) {
    messages.value.push({ role: 'error', text: `요청 실패: ${e.message}` })
  } finally {
    loading.value = false
    scrollToBottom()
  }
}

function onKeydown(e) {
  // Enter는 전송, Shift+Enter는 줄바꿈. 한글 조합 중 Enter는 무시한다.
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    send()
  }
}

function clear() {
  messages.value = []
}
</script>

<template>
  <section class="panel chat">
    <header class="panel-head">
      <h2>질문하기</h2>
      <button class="ghost" :disabled="!messages.length || loading" @click="clear">대화 지우기</button>
    </header>

    <div ref="listEl" class="messages">
      <p v-if="!messages.length" class="empty">
        등록한 문서를 근거로 답변합니다. 아래에 질문을 입력하세요.
      </p>

      <div v-for="(m, i) in messages" :key="i" class="msg" :class="m.role">
        <div class="bubble">{{ m.text }}</div>

        <details v-if="m.thinking" class="thinking">
          <summary>모델의 생각 과정 보기</summary>
          <pre>{{ m.thinking }}</pre>
        </details>

        <div v-if="m.role === 'assistant'" class="meta">
          <span v-if="m.sources.length">
            참고 문서:
            <span v-for="s in m.sources" :key="s" class="chip">{{ s }}</span>
          </span>
          <span v-else class="warn">참고한 문서 없음</span>
          <span class="time">{{ m.seconds }}초</span>
        </div>
      </div>

      <div v-if="loading" class="msg assistant">
        <div class="bubble loading">답변 생성 중… (첫 질문은 모델을 올리느라 수십 초 걸릴 수 있어요)</div>
      </div>
    </div>

    <form class="composer" @submit.prevent="send">
      <textarea
        v-model="question"
        rows="3"
        placeholder="질문을 입력하세요 (Enter 전송, Shift+Enter 줄바꿈)"
        :disabled="loading"
        @keydown="onKeydown"
      />
      <button type="submit" :disabled="loading || !question.trim()">전송</button>
    </form>
    <p class="notice">질문과 답변, 접속 IP는 서비스 개선을 위해 저장됩니다. 개인정보는 입력하지 마세요.</p>
  </section>
</template>
