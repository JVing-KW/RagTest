<script setup>
import { nextTick, ref, watch } from 'vue'
import { uploadDocument } from '../api'
import { toast } from '../utils'
import Icon from './Icon.vue'

// 입력창: Enter 전송, Shift+Enter 줄바꿈, 생성 중에는 중지 버튼. + 버튼으로 문서를 지식에 바로 등록
const props = defineProps({ busy: Boolean, autofocus: Boolean })
const emit = defineEmits(['send', 'stop'])

const text = ref('')
const el = ref(null)
const fileInput = ref(null)
const uploading = ref(false)

function resize() {
  const t = el.value
  if (!t) return
  t.style.height = 'auto'
  t.style.height = `${Math.min(t.scrollHeight, 240)}px`
}
watch(text, () => nextTick(resize))

function submit() {
  const q = text.value.trim()
  if (!q || props.busy) return
  emit('send', q)
  text.value = ''
}

function onKeydown(e) {
  // 한글 조합 중 Enter 는 무시
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    submit()
  }
}

async function onFiles(e) {
  const files = [...(e.target.files ?? [])]
  e.target.value = ''
  if (!files.length) return
  uploading.value = true
  try {
    for (const f of files) {
      const res = await uploadDocument(f)
      toast(`"${res.source}" 등록 완료 (${res.chunks}개 청크)`)
    }
  } catch (err) {
    toast(`문서 등록 실패: ${err.message}`, 'error')
  } finally {
    uploading.value = false
  }
}

defineExpose({
  focus: () => el.value?.focus(),
  setText: (v) => {
    text.value = v
    nextTick(() => el.value?.focus())
  },
})
</script>

<template>
  <form class="composer" @submit.prevent="submit">
    <textarea
      ref="el"
      v-model="text"
      rows="1"
      placeholder="메시지를 입력하세요"
      :autofocus="autofocus"
      @keydown="onKeydown"
    />
    <div class="composer-bar">
      <button
        type="button"
        class="icon-btn round"
        :disabled="uploading"
        title="문서 등록 (.txt, .md) — 지식에 추가되어 모든 대화에서 검색됩니다"
        @click="fileInput.click()"
      >
        <Icon :name="uploading ? 'upload' : 'plus'" />
      </button>
      <input ref="fileInput" type="file" accept=".txt,.md" multiple hidden @change="onFiles" />
      <span class="composer-hint">Enter 전송 · Shift+Enter 줄바꿈</span>
      <button v-if="busy" type="button" class="send stop" title="중지" @click="emit('stop')">
        <Icon name="stop" :size="16" />
      </button>
      <button v-else type="submit" class="send" :disabled="!text.trim()" title="보내기">
        <Icon name="send" :size="16" />
      </button>
    </div>
  </form>
</template>
