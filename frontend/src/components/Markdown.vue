<script setup>
import DOMPurify from 'dompurify'
import { marked } from 'marked'
import { computed } from 'vue'
import { copyText, toast } from '../utils'

// 모델 답변(마크다운)을 HTML 로 바꿔 보여준다. 모델 출력에 HTML 이 섞일 수 있어 DOMPurify 로 정리한다.
const props = defineProps({ source: { type: String, default: '' } })

marked.use({ gfm: true, breaks: true })

const renderer = new marked.Renderer()
renderer.code = ({ text, lang }) => {
  const escaped = text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
  const label = (lang || 'text').replace(/[^\w+-]/g, '')
  return `<div class="code-block"><div class="code-head"><span>${label}</span><button type="button" class="code-copy">복사</button></div><pre><code>${escaped}</code></pre></div>`
}
renderer.link = function ({ href, tokens }) {
  return `<a href="${href}" target="_blank" rel="noopener noreferrer">${this.parser.parseInline(tokens)}</a>`
}

// 이미지는 불러오지 않고 설명만 보여준다. 브라우저는 이미지를 클릭 없이 요청하므로, 답변에 든 주소로 대화 내용이 나갈 수 있다.
renderer.image = ({ text }) => `[이미지: ${text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;') || '설명 없음'}]`

// 마크다운에 필요한 것만 허용한다. src, style 처럼 외부 주소를 불러올 수 있는 속성은 넣지 않는다.
const ALLOWED_TAGS = [
  'p', 'br', 'hr', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'strong', 'b', 'em', 'i', 'del', 's', 'sub', 'sup', 'a', 'blockquote',
  'ul', 'ol', 'li', 'input', 'table', 'thead', 'tbody', 'tr', 'th', 'td', 'div', 'span', 'button', 'pre', 'code',
]
const ALLOWED_ATTR = ['href', 'target', 'rel', 'class', 'type', 'start', 'align', 'checked', 'disabled']

const html = computed(() =>
  DOMPurify.sanitize(marked.parse(props.source || '', { renderer }), { ALLOWED_TAGS, ALLOWED_ATTR }),
)

async function onClick(e) {
  const btn = e.target.closest('.code-copy')
  if (!btn) return
  const code = btn.closest('.code-block')?.querySelector('code')?.textContent ?? ''
  toast((await copyText(code)) ? '코드를 복사했습니다' : '복사하지 못했습니다', 'info')
}
</script>

<template>
  <!-- eslint-disable-next-line vue/no-v-html -->
  <div class="markdown" @click="onClick" v-html="html" />
</template>
