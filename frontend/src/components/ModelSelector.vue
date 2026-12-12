<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { listModels } from '../api'
import { formatBytes } from '../utils'
import Icon from './Icon.vue'

// 상단의 모델 선택. 목록은 Colab Ollama 에 받아 둔 모델(임베딩 모델 제외)
const model = defineModel({ type: String, default: '' })
const props = defineProps({ disabled: Boolean })

const models = ref([])
const defaultModel = ref('')
const error = ref('')
const open = ref(false)

const current = computed(() => model.value || defaultModel.value || '모델')

onMounted(async () => {
  try {
    const res = await listModels()
    models.value = res.models
    defaultModel.value = res.default
    error.value = res.error ?? ''
    // 저장된 모델이 더 이상 없으면 기본 모델로
    if (model.value && !res.models.some((m) => m.name === model.value)) model.value = ''
  } catch (e) {
    error.value = e.message
  }
  document.addEventListener('click', close)
})
onUnmounted(() => document.removeEventListener('click', close))

function close() {
  open.value = false
}

function pick(name) {
  model.value = name === defaultModel.value ? '' : name
  open.value = false
}
</script>

<template>
  <div class="model-selector" @click.stop>
    <button class="model-button" :disabled="props.disabled" @click="open = !open">
      <span>{{ current }}</span>
      <Icon name="chevronDown" :size="16" />
    </button>
    <div v-if="open" class="menu model-menu">
      <p v-if="error" class="menu-note warn"><Icon name="alert" :size="14" /> {{ error }}</p>
      <button
        v-for="m in models"
        :key="m.name"
        class="model-option"
        :class="{ active: m.name === (model || defaultModel) }"
        @click="pick(m.name)"
      >
        <span class="model-name">{{ m.name }}</span>
        <span class="model-meta">
          <template v-if="m.parameterSize">{{ m.parameterSize }}</template>
          <template v-if="m.size"> · {{ formatBytes(m.size) }}</template>
          <template v-if="m.name === defaultModel"> · 기본</template>
        </span>
        <Icon v-if="m.name === (model || defaultModel)" name="check" :size="16" />
      </button>
      <p class="menu-note">모델은 Colab 노트북에서 받아 둔 것만 보입니다.</p>
    </div>
  </div>
</template>
