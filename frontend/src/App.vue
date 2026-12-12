<script setup>
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import SettingsModal from './components/SettingsModal.vue'
import Sidebar from './components/Sidebar.vue'
import { toasts } from './utils'

// 화면 구성: 왼쪽 사이드바(대화 목록) + 오른쪽 본문(채팅 / 지식 / 질문 기록)
const route = useRoute()
const narrow = window.matchMedia('(max-width: 900px)')
const sidebarOpen = ref(!narrow.matches)
const settingsOpen = ref(false)

// 좁은 화면에서는 이동하면 사이드바를 닫는다
watch(() => route.fullPath, () => {
  if (narrow.matches) sidebarOpen.value = false
})

function onKey(e) {
  // Ctrl/Cmd + Shift + S: 사이드바 열고 닫기
  if ((e.ctrlKey || e.metaKey) && e.shiftKey && e.key.toLowerCase() === 's') {
    e.preventDefault()
    sidebarOpen.value = !sidebarOpen.value
  }
}
onMounted(() => window.addEventListener('keydown', onKey))
onUnmounted(() => window.removeEventListener('keydown', onKey))
</script>

<template>
  <div class="app" :class="{ 'sidebar-open': sidebarOpen }">
    <Sidebar
      :open="sidebarOpen"
      @close="sidebarOpen = false"
      @open-settings="settingsOpen = true"
    />
    <div v-if="sidebarOpen" class="sidebar-backdrop" @click="sidebarOpen = false" />

    <main class="main">
      <router-view v-slot="{ Component }">
        <component
          :is="Component"
          :sidebar-open="sidebarOpen"
          @toggle-sidebar="sidebarOpen = !sidebarOpen"
        />
      </router-view>
    </main>

    <SettingsModal v-if="settingsOpen" @close="settingsOpen = false" />

    <div class="toasts">
      <div v-for="t in toasts" :key="t.id" class="toast" :class="t.type">{{ t.message }}</div>
    </div>
  </div>
</template>
