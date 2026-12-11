<script setup>
import { ref } from 'vue'
import { addDocument, uploadDocument } from '../api'

const mode = ref('text')
const source = ref('')
const content = ref('')
const file = ref(null)
const fileInput = ref(null)
const loading = ref(false)
const history = ref([])
const error = ref('')

function onFile(e) {
  file.value = e.target.files[0] ?? null
}

async function submit() {
  error.value = ''
  loading.value = true
  try {
    let res
    if (mode.value === 'text') {
      res = await addDocument(source.value.trim() || '메모', content.value)
      content.value = ''
      source.value = ''
    } else {
      res = await uploadDocument(file.value)
      file.value = null
      fileInput.value.value = ''
    }
    history.value.unshift(res)
  } catch (e) {
    error.value = `등록 실패: ${e.message}`
  } finally {
    loading.value = false
  }
}

const canSubmit = () =>
  !loading.value && (mode.value === 'text' ? content.value.trim() : file.value)
</script>

<template>
  <section class="panel docs">
    <header class="panel-head">
      <h2>문서 등록</h2>
    </header>

    <div class="tabs">
      <button :class="{ active: mode === 'text' }" @click="mode = 'text'">텍스트</button>
      <button :class="{ active: mode === 'file' }" @click="mode = 'file'">파일 (.txt / .md)</button>
    </div>

    <form class="doc-form" @submit.prevent="submit">
      <template v-if="mode === 'text'">
        <input v-model="source" placeholder="문서 이름 (예: 회사 규정)" />
        <textarea v-model="content" rows="10" placeholder="참고할 내용을 붙여 넣으세요" />
      </template>
      <input v-else ref="fileInput" type="file" accept=".txt,.md" @change="onFile" />

      <button type="submit" :disabled="!canSubmit()">
        {{ loading ? '임베딩 중…' : '등록' }}
      </button>
    </form>

    <p v-if="error" class="error">{{ error }}</p>

    <ul v-if="history.length" class="history">
      <li v-for="(h, i) in history" :key="i">
        <span class="chip">{{ h.source }}</span> {{ h.chunks }}개 청크 저장
      </li>
    </ul>
  </section>
</template>
