<script setup>
import { computed, ref } from 'vue'
import { settings } from '../stores/settings'
import { copyText, splitGeneralNotice, toast } from '../utils'
import Icon from './Icon.vue'
import Markdown from './Markdown.vue'

const props = defineProps({
  message: { type: Object, required: true },
  last: Boolean, // 마지막 답변이면 다시 생성 버튼을 보여 준다
  busy: Boolean,
})
const emit = defineEmits(['regenerate', 'edit', 'open-sources'])

const m = computed(() => props.message)
// 일반 지식으로 답했다는 안내 문구는 본문에서 떼어 배지로 보여 준다
const parsed = computed(() =>
  m.value.role === 'assistant' ? splitGeneralNotice(m.value.content) : { general: false, body: m.value.content ?? '' },
)
const isGeneral = computed(() => parsed.value.general)
const body = computed(() => parsed.value.body)

// 관련도가 이보다 낮은 출처는 보이지 않는다 (백엔드 기준 중 낮은 쪽: 벡터 0.5, 키워드 0.34).
// 지금은 백엔드가 이미 빼고 보내므로, 기준을 바꾸기 전에 저장된 예전 대화의 출처를 가리는 용도다
const MIN_SOURCE_SCORE = 0.34
// 일반 지식으로 답했으면 검색된 문서를 쓰지 않은 것이므로 출처를 모두 숨긴다
const visibleSources = computed(() =>
  isGeneral.value ? [] : (m.value.sources ?? []).filter((s) => s.score == null || s.score >= MIN_SOURCE_SCORE),
)

// 출처를 문서 이름별로 묶는다
const sourceGroups = computed(() => {
  const map = new Map()
  for (const s of visibleSources.value) {
    if (!map.has(s.source)) map.set(s.source, [])
    map.get(s.source).push(s)
  }
  return [...map.entries()].map(([source, chunks]) => ({ source, chunks }))
})

const thinkingOpen = ref(false)
const editing = ref(false)
const draft = ref('')
const copied = ref(false)

async function copy() {
  copied.value = await copyText(m.value.content ?? '')
  if (!copied.value) toast('복사하지 못했습니다', 'error')
  setTimeout(() => (copied.value = false), 1500)
}

function startEdit() {
  draft.value = m.value.content
  editing.value = true
}

function saveEdit() {
  const t = draft.value.trim()
  editing.value = false
  if (t && t !== m.value.content) emit('edit', t)
}

const seconds = computed(() => (m.value.elapsedMs ? (m.value.elapsedMs / 1000).toFixed(1) : null))
</script>

<template>
  <!-- 사용자 메시지 -->
  <div v-if="m.role === 'user'" class="message user">
    <div v-if="editing" class="edit-box">
      <textarea v-model="draft" rows="3" @keydown.enter.exact.prevent="saveEdit" @keydown.esc="editing = false" />
      <div class="edit-actions">
        <button class="btn ghost" @click="editing = false">취소</button>
        <button class="btn primary" @click="saveEdit">보내기</button>
      </div>
    </div>
    <template v-else>
      <div class="user-bubble">{{ m.content }}</div>
      <div class="actions">
        <button class="icon-btn" :disabled="busy" title="수정해서 다시 보내기" @click="startEdit"><Icon name="edit" :size="15" /></button>
        <button class="icon-btn" title="복사" @click="copy"><Icon :name="copied ? 'check' : 'copy'" :size="15" /></button>
      </div>
    </template>
  </div>

  <!-- 모델 답변 -->
  <div v-else class="message assistant">
    <div class="avatar"><Icon name="sparkle" :size="16" /></div>
    <div class="assistant-body">
      <div class="assistant-name">
        {{ m.model || '답변' }}
        <span v-if="isGeneral" class="badge warn" title="검색된 문서와 관련이 없어 모델의 일반 지식으로 답했습니다">일반 지식</span>
        <span v-else-if="visibleSources.length && !m.streaming" class="badge ok">문서 근거</span>
      </div>

      <!-- 생각 과정 -->
      <div v-if="settings.showThinking && m.thinking" class="thinking" :class="{ open: thinkingOpen }">
        <button class="thinking-toggle" @click="thinkingOpen = !thinkingOpen">
          <Icon name="brain" :size="15" />
          <span v-if="m.streaming && !m.content" class="shimmer">생각하는 중…</span>
          <span v-else>생각 과정</span>
          <Icon :name="thinkingOpen ? 'chevronDown' : 'chevronRight'" :size="14" />
        </button>
        <pre v-if="thinkingOpen" class="thinking-text">{{ m.thinking }}</pre>
      </div>

      <!-- 본문 -->
      <div v-if="m.streaming && !m.content && !m.thinking" class="typing"><span /><span /><span /></div>
      <Markdown v-if="body" :source="body" />
      <span v-if="m.streaming && m.content" class="cursor" />

      <p v-if="m.stopped" class="note">중지됨</p>
      <div v-if="m.error" class="error-box"><Icon name="alert" :size="15" /> {{ m.error }}</div>

      <!-- 출처 -->
      <div v-if="sourceGroups.length && !m.streaming" class="sources">
        <button
          v-for="g in sourceGroups"
          :key="g.source"
          class="source-chip"
          :title="`${g.source} — 관련 청크 ${g.chunks.length}개`"
          @click="emit('open-sources', g)"
        >
          <Icon name="file" :size="13" />
          {{ g.source }}
          <span class="count">{{ g.chunks.length }}</span>
        </button>
      </div>

      <div v-if="!m.streaming" class="actions">
        <button class="icon-btn" title="복사" @click="copy"><Icon :name="copied ? 'check' : 'copy'" :size="15" /></button>
        <button v-if="last" class="icon-btn" :disabled="busy" title="다시 생성" @click="emit('regenerate')"><Icon name="refresh" :size="15" /></button>
        <span v-if="seconds" class="meta">{{ seconds }}초</span>
      </div>
    </div>
  </div>
</template>
