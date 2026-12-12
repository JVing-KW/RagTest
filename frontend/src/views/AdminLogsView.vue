<script setup>
import { computed, onMounted, ref } from 'vue'
import { listChatLogs } from '../api'
import Icon from '../components/Icon.vue'
import { settings } from '../stores/settings'
import { formatDateTime } from '../utils'

// 서버(chat_log)에 저장된 질문 기록. 관리자 토큰이 필요하다
defineProps({ sidebarOpen: Boolean })
const emit = defineEmits(['toggle-sidebar'])

const SIZE = 20
const page = ref(0)
const total = ref(0)
const items = ref([])
const loading = ref(false)
const error = ref('')
const expanded = ref(null)
const tokenInput = ref('')

const pages = computed(() => Math.max(1, Math.ceil(total.value / SIZE)))

async function load() {
  if (!settings.adminToken) return
  loading.value = true
  error.value = ''
  try {
    const res = await listChatLogs(settings.adminToken, page.value, SIZE)
    items.value = res.items
    total.value = res.total
  } catch (e) {
    error.value = e.status === 401 ? '관리자 토큰이 맞지 않습니다.'
      : e.status === 404 ? '서버에 ADMIN_TOKEN 이 설정되어 있지 않아 조회 기능이 꺼져 있습니다.'
        : e.message
    items.value = []
  } finally {
    loading.value = false
  }
}

function go(p) {
  page.value = Math.min(Math.max(p, 0), pages.value - 1)
  load()
}

function saveToken() {
  settings.adminToken = tokenInput.value.trim()
  load()
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="topbar">
      <button v-if="!sidebarOpen" class="icon-btn" title="사이드바 열기" @click="emit('toggle-sidebar')"><Icon name="sidebar" /></button>
      <h1 class="page-title"><Icon name="history" /> 질문 기록</h1>
      <div class="topbar-spacer" />
      <button v-if="settings.adminToken" class="icon-btn" title="새로고침" @click="load"><Icon name="refresh" :size="16" /></button>
    </header>

    <div class="page-body">
      <p class="page-desc">모든 사용자의 질문과 답변이 서버에 저장된 기록입니다. 최신 순으로 보여 줍니다.</p>

      <div v-if="!settings.adminToken" class="card">
        <label for="logs-token">관리자 토큰</label>
        <p class="hint">서버 <code>.env</code>의 <code>ADMIN_TOKEN</code> 값을 입력하세요. 이 브라우저에만 저장됩니다.</p>
        <div class="inline">
          <input id="logs-token" v-model="tokenInput" type="password" placeholder="ADMIN_TOKEN" @keydown.enter="saveToken" />
          <button class="btn primary" @click="saveToken">확인</button>
        </div>
      </div>

      <template v-else>
        <p v-if="error" class="error-box"><Icon name="alert" :size="15" /> {{ error }}</p>
        <p v-else-if="loading && !items.length" class="hint">불러오는 중…</p>
        <p v-else-if="!items.length" class="hint">아직 기록이 없습니다.</p>

        <div v-else class="log-table">
          <div class="log-row head">
            <span>시각</span><span>질문</span><span>모델</span><span>시간</span><span>IP</span>
          </div>
          <template v-for="it in items" :key="it.id">
            <div class="log-row" :class="{ failed: it.error, open: expanded === it.id }" @click="expanded = expanded === it.id ? null : it.id">
              <span class="meta">{{ formatDateTime(it.createdAt) }}</span>
              <span class="log-q">
                <Icon v-if="it.error" name="alert" :size="14" />
                {{ it.question }}
              </span>
              <span class="meta">{{ it.model || '-' }}</span>
              <span class="meta">{{ (it.elapsedMs / 1000).toFixed(1) }}초</span>
              <span class="meta">{{ it.clientIp || '-' }}</span>
            </div>
            <div v-if="expanded === it.id" class="log-detail">
              <div><strong>답변</strong><pre>{{ it.answer || '(없음)' }}</pre></div>
              <div v-if="it.sources?.length"><strong>참고 문서</strong> {{ it.sources.join(', ') }}</div>
              <div v-if="it.error" class="error-box"><Icon name="alert" :size="15" /> {{ it.error }}</div>
            </div>
          </template>
        </div>

        <div v-if="total > SIZE" class="pager">
          <button class="btn ghost" :disabled="page === 0" @click="go(page - 1)">이전</button>
          <span class="meta">{{ page + 1 }} / {{ pages }} (총 {{ total }}건)</span>
          <button class="btn ghost" :disabled="page >= pages - 1" @click="go(page + 1)">다음</button>
        </div>
        <p v-else class="meta">총 {{ total }}건</p>
      </template>
    </div>
  </div>
</template>
