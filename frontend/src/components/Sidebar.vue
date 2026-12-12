<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { chats, deleteChat, groupLabel, renameChat, togglePin } from '../stores/chats'
import Icon from './Icon.vue'

defineProps({ open: Boolean })
const emit = defineEmits(['close', 'open-settings'])

const route = useRoute()
const router = useRouter()
const query = ref('')
const menuFor = ref(null)
const editingId = ref(null)
const editTitle = ref('')
const editInput = ref(null)

// 검색: 제목과 메시지 내용
const filtered = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return chats.value
  return chats.value.filter(
    (c) => c.title.toLowerCase().includes(q) || c.messages.some((m) => m.content?.toLowerCase().includes(q)),
  )
})

// 고정 → 오늘 / 어제 / 지난 7일 / 지난 30일 / 월별
const groups = computed(() => {
  const out = []
  const pinned = filtered.value.filter((c) => c.pinned)
  if (pinned.length) out.push({ label: '고정됨', items: pinned })
  for (const c of filtered.value.filter((c) => !c.pinned)) {
    const label = groupLabel(c.updatedAt)
    let g = out.find((x) => x.label === label)
    if (!g) out.push((g = { label, items: [] }))
    g.items.push(c)
  }
  return out
})

const activeId = computed(() => (route.name === 'chat' ? route.params.id : null))

function newChat() {
  router.push('/')
}

async function startRename(c) {
  menuFor.value = null
  editingId.value = c.id
  editTitle.value = c.title
  await nextTick()
  editInput.value?.[0]?.focus()
  editInput.value?.[0]?.select()
}

function finishRename() {
  if (editingId.value) renameChat(editingId.value, editTitle.value)
  editingId.value = null
}

function remove(c) {
  menuFor.value = null
  if (!confirm(`"${c.title}" 대화를 삭제할까요?`)) return
  deleteChat(c.id)
  if (activeId.value === c.id) router.push('/')
}

function pin(c) {
  menuFor.value = null
  togglePin(c.id)
}

const closeMenu = () => (menuFor.value = null)
onMounted(() => document.addEventListener('click', closeMenu))
onUnmounted(() => document.removeEventListener('click', closeMenu))
</script>

<template>
  <aside class="sidebar" :class="{ open }">
    <div class="sidebar-top">
      <router-link to="/" class="brand">
        <span class="brand-mark"><Icon name="sparkle" :size="16" /></span>
        RagTest
      </router-link>
      <button class="icon-btn" title="사이드바 닫기 (Ctrl+Shift+S)" @click="emit('close')">
        <Icon name="sidebar" />
      </button>
    </div>

    <button class="new-chat" @click="newChat">
      <Icon name="edit" :size="16" />
      새 채팅
    </button>

    <div class="sidebar-search">
      <Icon name="search" :size="15" />
      <input v-model="query" placeholder="대화 검색" />
    </div>

    <nav class="sidebar-nav">
      <router-link to="/knowledge" class="nav-item">
        <Icon name="book" :size="16" />
        지식 (문서)
      </router-link>
      <router-link to="/admin/logs" class="nav-item">
        <Icon name="history" :size="16" />
        질문 기록
      </router-link>
    </nav>

    <div class="chat-list">
      <p v-if="!groups.length" class="chat-list-empty">
        {{ query ? '검색 결과가 없습니다' : '아직 대화가 없습니다' }}
      </p>
      <section v-for="g in groups" :key="g.label" class="chat-group">
        <h3>{{ g.label }}</h3>
        <div
          v-for="c in g.items"
          :key="c.id"
          class="chat-item"
          :class="{ active: c.id === activeId, 'menu-open': menuFor === c.id }"
        >
          <input
            v-if="editingId === c.id"
            ref="editInput"
            v-model="editTitle"
            class="chat-rename"
            @keydown.enter="finishRename"
            @keydown.esc="editingId = null"
            @blur="finishRename"
          />
          <router-link v-else :to="`/c/${c.id}`" class="chat-link" :title="c.title" @dblclick.prevent="startRename(c)">
            <Icon v-if="c.pinned" name="pin" :size="13" class="pin-icon" />
            <span>{{ c.title }}</span>
          </router-link>

          <button class="icon-btn chat-more" title="더보기" @click.stop="menuFor = menuFor === c.id ? null : c.id">
            <Icon name="more" :size="16" />
          </button>
          <div v-if="menuFor === c.id" class="menu" @click.stop>
            <button @click="pin(c)"><Icon name="pin" :size="15" />{{ c.pinned ? '고정 해제' : '고정' }}</button>
            <button @click="startRename(c)"><Icon name="edit" :size="15" />이름 바꾸기</button>
            <button class="danger" @click="remove(c)"><Icon name="trash" :size="15" />삭제</button>
          </div>
        </div>
      </section>
    </div>

    <div class="sidebar-bottom">
      <button class="nav-item" @click="emit('open-settings')">
        <Icon name="settings" :size="16" />
        설정
      </button>
    </div>
  </aside>
</template>
