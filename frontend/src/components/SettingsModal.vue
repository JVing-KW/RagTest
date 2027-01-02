<script setup>
import { ref } from 'vue'
import { deleteAllChats } from '../stores/chats'
import { settings } from '../stores/settings'
import { toast } from '../utils'
import Icon from './Icon.vue'

const emit = defineEmits(['close'])
const tab = ref('general')
const token = ref(settings.adminToken)

function saveToken() {
  settings.adminToken = token.value.trim()
  toast('관리자 토큰을 저장했습니다')
}

function clearChats() {
  if (!confirm('이 브라우저에 저장된 대화를 모두 지울까요? 서버의 질문 기록은 지워지지 않습니다.')) return
  deleteAllChats()
  toast('대화를 모두 지웠습니다')
}
</script>

<template>
  <div class="modal-backdrop" @click.self="emit('close')">
    <div class="modal settings" role="dialog" aria-label="설정">
      <header class="modal-head">
        <h2>설정</h2>
        <button class="icon-btn" title="닫기" @click="emit('close')"><Icon name="close" /></button>
      </header>

      <div class="settings-body">
        <nav class="settings-tabs">
          <button :class="{ active: tab === 'general' }" @click="tab = 'general'">
            <Icon name="settings" :size="16" />일반
          </button>
          <button :class="{ active: tab === 'chats' }" @click="tab = 'chats'">
            <Icon name="history" :size="16" />대화
          </button>
          <button :class="{ active: tab === 'admin' }" @click="tab = 'admin'">
            <Icon name="alert" :size="16" />관리자
          </button>
        </nav>

        <section v-if="tab === 'general'" class="settings-panel">
          <div class="field">
            <label>테마</label>
            <div class="segmented">
              <button :class="{ active: settings.theme === 'light' }" @click="settings.theme = 'light'">
                <Icon name="sun" :size="15" />라이트
              </button>
              <button :class="{ active: settings.theme === 'dark' }" @click="settings.theme = 'dark'">
                <Icon name="moon" :size="15" />다크
              </button>
              <button :class="{ active: settings.theme === 'system' }" @click="settings.theme = 'system'">
                시스템
              </button>
            </div>
          </div>
          <div class="field row">
            <div>
              <label>생각 과정 표시</label>
              <p class="hint">thinking 모델이 답하기 전에 생각한 내용을 접어서 보여 줍니다.</p>
            </div>
            <input v-model="settings.showThinking" type="checkbox" class="switch" />
          </div>
        </section>

        <section v-else-if="tab === 'chats'" class="settings-panel">
          <div class="field">
            <label>대화 저장 위치</label>
            <p class="hint">
              대화 목록은 이 브라우저에만 저장됩니다. 다른 기기나 브라우저에서는 보이지 않습니다.
              질문과 답변은 서비스 개선을 위해 서버(질문 기록)에도 한 건씩 저장됩니다.
            </p>
          </div>
          <div class="field">
            <button class="btn danger" @click="clearChats"><Icon name="trash" :size="15" />모든 대화 지우기</button>
          </div>
        </section>

        <section v-else class="settings-panel">
          <div class="field">
            <label for="admin-token">관리자 토큰</label>
            <p class="hint">서버 <code>.env</code>의 <code>ADMIN_TOKEN</code> 값입니다. 질문 기록 조회, 문서 삭제·교체, 큰 문서 등록에 쓰이며, 이 브라우저에만 저장됩니다.</p>
            <div class="inline">
              <input id="admin-token" v-model="token" type="password" placeholder="ADMIN_TOKEN" autocomplete="off" />
              <button class="btn" @click="saveToken">저장</button>
            </div>
          </div>
        </section>
      </div>
    </div>
  </div>
</template>
