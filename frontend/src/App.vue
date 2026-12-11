<script setup>
import ChatPanel from './components/ChatPanel.vue'
import DocumentPanel from './components/DocumentPanel.vue'
</script>

<template>
  <div class="layout">
    <header class="topbar">
      <h1>RagTest</h1>
      <span class="sub">문서 기반 질의응답 · Ollama + pgvector</span>
    </header>
    <main class="grid">
      <DocumentPanel />
      <ChatPanel />
    </main>
  </div>
</template>
