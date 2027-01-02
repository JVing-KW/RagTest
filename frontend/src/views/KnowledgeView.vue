<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { addDocument, deleteDocument, getDocument, listDocuments, listIngestJobs, restartIngestJob, uploadDocument } from '../api'
import Icon from '../components/Icon.vue'
import { settings } from '../stores/settings'
import { formatDateTime, ingestMessage, toast } from '../utils'

// 지식(문서) 관리: 목록, 파일 업로드(끌어다 놓기), 텍스트 붙여넣기, 청크 보기, 삭제(관리자). 큰 문서 등록과 이미 있는 문서 교체도 관리자만 할 수 있다
defineProps({ sidebarOpen: Boolean })
const emit = defineEmits(['toggle-sidebar'])

const route = useRoute()
const router = useRouter()

const docs = ref([])
const loading = ref(true)
const error = ref('')
const query = ref('')
const dragging = ref(false)
const uploading = ref(false)
const fileInput = ref(null)
// 법령: 조문·항 단위로 자르고, 같은 이름의 개정본은 바뀐 조·항만 고친다
const asLaw = ref(false)
const docType = () => (asLaw.value ? 'law' : undefined)

const textOpen = ref(false)
const textName = ref('')
const textBody = ref('')

const selected = ref(null) // { doc, chunks }

const filtered = computed(() => {
  const q = query.value.trim().toLowerCase()
  return q ? docs.value.filter((d) => d.source.normalize('NFC').toLowerCase().includes(q)) : docs.value
})
const totalChunks = computed(() => docs.value.reduce((n, d) => n + d.chunks, 0))

async function load() {
  loading.value = true
  error.value = ''
  try {
    docs.value = await listDocuments()
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
  loadJobs()
}

// ---------------------------------------------------------------- 배치 작업 (큰 문서의 임베딩·저장)
const jobs = ref([])
const JOB_LABEL = { PENDING: '대기', RUNNING: '처리 중', COMPLETED: '완료', FAILED: '실패', CANCELED: '취소' }
const isActive = (j) => j.status === 'PENDING' || j.status === 'RUNNING'
// 대기·처리 중인 작업과 최근 사흘 안의 작업만 보여 준다
const recentJobs = computed(() =>
  jobs.value.filter((j) => isActive(j) || Date.now() - new Date(j.createdAt).getTime() < 3 * 86_400_000),
)
let jobTimer = null

async function loadJobs() {
  try {
    const before = jobs.value.filter(isActive).length
    jobs.value = await listIngestJobs(10)
    const active = jobs.value.filter(isActive).length
    // 진행 중인 작업이 끝나면 문서 목록도 새로 고친다
    if (before > active) docs.value = await listDocuments()
    clearTimeout(jobTimer)
    // 처리 중이면 3초마다, 대기 중이면(정해진 시간까지 기다림) 1분마다 확인
    if (jobs.value.some((j) => j.status === 'RUNNING')) jobTimer = setTimeout(loadJobs, 3000)
    else if (active) jobTimer = setTimeout(loadJobs, 60_000)
  } catch {
    // 배치 목록을 못 불러와도 문서 화면은 그대로 쓴다
  }
}

async function restartJob(job) {
  try {
    await restartIngestJob(job.id)
    toast(`"${job.source}" 작업을 다시 대기열에 넣었습니다. 다음 배치 때 이어서 처리합니다`)
    loadJobs()
  } catch (e) {
    toast(`재시작 실패: ${e.message}`, 'error')
  }
}

onUnmounted(() => clearTimeout(jobTimer))

function registerError(e) {
  if (e.status === 404) return '서버에 관리자 토큰이 설정되어 있지 않아 큰 문서를 등록하거나 이미 있는 문서를 바꿀 수 없습니다'
  if (e.status !== 401) return `등록 실패: ${e.message}`
  return settings.adminToken
    ? '큰 문서와 같은 이름의 문서 교체는 관리자만 할 수 있습니다. 저장된 관리자 토큰이 맞지 않습니다'
    : '큰 문서와 같은 이름의 문서 교체는 관리자만 할 수 있습니다. 새 이름으로 올리거나 설정에서 관리자 토큰을 입력하세요'
}

async function uploadFiles(files) {
  const list = [...files].filter((f) => /\.(txt|md)$/i.test(f.name))
  if (!list.length) {
    toast('.txt 또는 .md 파일만 올릴 수 있습니다', 'error')
    return
  }
  uploading.value = true
  try {
    for (const f of list) {
      const res = await uploadDocument(f, docType(), settings.adminToken)
      toast(ingestMessage(res))
    }
    await load()
  } catch (e) {
    toast(registerError(e), 'error')
  } finally {
    uploading.value = false
  }
}

function onDrop(e) {
  dragging.value = false
  uploadFiles(e.dataTransfer.files)
}

function onPick(e) {
  uploadFiles(e.target.files)
  e.target.value = ''
}

// 이름을 비우면 서로의 메모를 바꾸려 하지 않도록 시각을 붙인다
const defaultName = () => `메모 ${new Date().toLocaleString('sv-SE')}`

async function addText() {
  if (!textBody.value.trim()) return
  uploading.value = true
  try {
    const res = await addDocument(textName.value.trim() || defaultName(), textBody.value, docType(), settings.adminToken)
    toast(ingestMessage(res))
    textOpen.value = false
    textName.value = ''
    textBody.value = ''
    await load()
  } catch (e) {
    toast(registerError(e), 'error')
  } finally {
    uploading.value = false
  }
}

function open(doc) {
  router.replace({ query: { doc: doc.id } })
}

async function openDoc(id) {
  if (!id) {
    selected.value = null
    return
  }
  try {
    const chunks = await getDocument(id)
    const doc = docs.value.find((d) => d.id === id) ?? { id, source: '문서', chunks: chunks.length }
    selected.value = { doc, chunks }
  } catch (e) {
    toast(`문서를 열 수 없습니다: ${e.message}`, 'error')
    router.replace({ query: {} })
  }
}

// ?doc=<id> 로 들어오면 그 문서를 연다 (채팅의 "문서 전체 보기")
watch(() => route.query.doc, openDoc)

async function remove(doc) {
  if (!settings.adminToken) {
    toast('삭제하려면 설정 → 관리자에서 관리자 토큰을 입력하세요', 'error')
    return
  }
  if (!confirm(`"${doc.source}" 문서(청크 ${doc.chunks}개)를 삭제할까요? 되돌릴 수 없습니다.`)) return
  try {
    const res = await deleteDocument(doc.id, settings.adminToken)
    toast(`삭제했습니다 (${res.deletedChunks}개 청크)`)
    if (route.query.doc === doc.id) router.replace({ query: {} })
    await load()
  } catch (e) {
    toast(e.status === 401 ? '관리자 토큰이 맞지 않습니다' : `삭제 실패: ${e.message}`, 'error')
  }
}

onMounted(async () => {
  await load()
  if (route.query.doc) openDoc(route.query.doc)
})
</script>

<template>
  <div class="page">
    <header class="topbar">
      <button v-if="!sidebarOpen" class="icon-btn" title="사이드바 열기" @click="emit('toggle-sidebar')"><Icon name="sidebar" /></button>
      <h1 class="page-title"><Icon name="book" /> 지식</h1>
      <div class="topbar-spacer" />
      <button class="btn" @click="textOpen = !textOpen"><Icon name="edit" :size="15" /> 텍스트로 추가</button>
      <button class="btn primary" :disabled="uploading" @click="fileInput.click()"><Icon name="upload" :size="15" /> 파일 올리기</button>
      <input ref="fileInput" type="file" accept=".txt,.md" multiple hidden @change="onPick" />
    </header>

    <div class="page-body">
      <p class="page-desc">
        여기에 등록한 문서는 모든 대화에서 검색되어 답변의 근거로 쓰입니다.
        문서는 약 500토큰 단위의 청크로 나뉘어 저장됩니다. 큰 문서 등록과 이미 있는 문서 교체는 관리자만 할 수 있습니다. 지금 {{ docs.length }}개 문서, {{ totalChunks }}개 청크가 있습니다.
      </p>

      <label class="law-toggle">
        <input v-model="asLaw" type="checkbox" />
        <span><b>법령으로 등록</b> — 조문·항 단위로 자릅니다. 같은 이름으로 개정본을 올리면 바뀐 조·항만 다시 임베딩합니다.</span>
      </label>

      <div v-if="textOpen" class="card text-form">
        <input v-model="textName" placeholder="문서 이름 (예: 회사 규정)" />
        <textarea v-model="textBody" rows="8" placeholder="참고할 내용을 붙여 넣으세요" />
        <div class="inline end">
          <button class="btn ghost" @click="textOpen = false">취소</button>
          <button class="btn primary" :disabled="!textBody.trim() || uploading" @click="addText">등록</button>
        </div>
      </div>

      <div
        class="dropzone"
        :class="{ dragging }"
        @dragover.prevent="dragging = true"
        @dragleave.prevent="dragging = false"
        @drop.prevent="onDrop"
        @click="fileInput.click()"
      >
        <Icon name="upload" :size="22" />
        <span>{{ uploading ? '등록하는 중…' : '.txt / .md 파일을 여기에 끌어다 놓거나 클릭해서 고르세요' }}</span>
      </div>

      <div v-if="recentJobs.length" class="card job-list">
        <strong class="job-title">배치 대기열 <span class="meta">청크가 많은 문서는 배치 서버가 정해진 시간에 나눠서 임베딩·저장합니다</span></strong>
        <div v-for="j in recentJobs" :key="j.id" class="job-row">
          <span class="job-status" :class="j.status.toLowerCase()">{{ JOB_LABEL[j.status] ?? j.status }}</span>
          <div class="job-main">
            <span>#{{ j.id }} {{ j.source }} <span class="meta">v{{ j.version }}</span></span>
            <div class="job-bar"><div :style="{ width: `${j.total ? (100 * j.written) / j.total : 0}%` }" /></div>
            <span class="meta">
              {{ j.written }} / {{ j.total }} 청크 · {{ formatDateTime(j.createdAt) }}<template v-if="j.attempts > 1"> · {{ j.attempts }}번째 시도</template>
              <template v-if="j.error"> · {{ j.error }}</template>
            </span>
          </div>
          <button v-if="j.status === 'FAILED' && j.id === Math.max(...jobs.filter((x) => x.source === j.source).map((x) => x.id))" class="btn" @click="restartJob(j)">
            <Icon name="refresh" :size="14" /> 다시 대기열에
          </button>
        </div>
      </div>

      <div class="list-toolbar">
        <div class="search-box">
          <Icon name="search" :size="15" />
          <input v-model="query" placeholder="문서 이름 검색" />
        </div>
        <button class="icon-btn" title="새로고침" @click="load"><Icon name="refresh" :size="16" /></button>
      </div>

      <p v-if="error" class="error-box"><Icon name="alert" :size="15" /> {{ error }}</p>
      <p v-else-if="loading" class="hint">불러오는 중…</p>
      <p v-else-if="!filtered.length" class="hint">등록된 문서가 없습니다.</p>

      <div v-else class="doc-list">
        <div v-for="d in filtered" :key="d.id" class="doc-row" :class="{ active: selected?.doc.id === d.id }" @click="open(d)">
          <Icon name="file" :size="18" />
          <div class="doc-main">
            <strong>{{ d.source }}</strong>
            <span class="meta">청크 {{ d.chunks }}개 · {{ d.chars.toLocaleString() }}자 · {{ formatDateTime(d.uploadedAt) }}</span>
          </div>
          <button class="icon-btn danger" title="삭제 (관리자)" @click.stop="remove(d)"><Icon name="trash" :size="16" /></button>
        </div>
      </div>
    </div>

    <!-- 청크 보기 -->
    <div v-if="selected" class="modal-backdrop" @click.self="router.replace({ query: {} })">
      <div class="modal sources-modal" role="dialog" :aria-label="selected.doc.source">
        <header class="modal-head">
          <h2><Icon name="file" :size="18" /> {{ selected.doc.source }}</h2>
          <button class="icon-btn" title="닫기" @click="router.replace({ query: {} })"><Icon name="close" /></button>
        </header>
        <div class="modal-body">
          <p class="hint">청크 {{ selected.chunks.length }}개. 청크끼리 약 50토큰씩 겹쳐 있어서 경계 부분이 두 번 나올 수 있습니다.</p>
          <article v-for="c in selected.chunks" :key="c.id" class="chunk">
            <div class="chunk-head"><span>청크 #{{ c.index ?? '?' }}</span><span class="meta">{{ c.content.length }}자</span></div>
            <pre>{{ c.content }}</pre>
          </article>
        </div>
      </div>
    </div>
  </div>
</template>
