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

const html = computed(() =>
  DOMPurify.sanitize(marked.parse(props.source || '', { renderer }), { ADD_ATTR: ['target'] }),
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
