import { reactive, watch } from 'vue'

// 브라우저(localStorage)에 저장되는 화면 설정
const KEY = 'ragtest.settings'

const defaults = {
  theme: 'system', // light | dark | system
  model: '', // 비어 있으면 서버 기본 모델
  adminToken: '', // 질문 기록 조회, 문서 삭제·교체, 큰 문서 등록용 (ADMIN_TOKEN)
  showThinking: true, // 모델의 생각 과정 표시
}

function load() {
  try {
    return { ...defaults, ...JSON.parse(localStorage.getItem(KEY) || '{}') }
  } catch {
    return { ...defaults }
  }
}

export const settings = reactive(load())

watch(settings, (v) => localStorage.setItem(KEY, JSON.stringify(v)), { deep: true })

// ---------------------------------------------------------------- 테마

const media = window.matchMedia('(prefers-color-scheme: dark)')

export function applyTheme() {
  const dark = settings.theme === 'dark' || (settings.theme === 'system' && media.matches)
  document.documentElement.classList.toggle('dark', dark)
}

watch(() => settings.theme, applyTheme)
media.addEventListener('change', applyTheme)
