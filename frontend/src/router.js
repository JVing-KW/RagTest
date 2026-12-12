import { createRouter, createWebHistory } from 'vue-router'
import ChatView from './views/ChatView.vue'

// nginx 의 try_files ... /index.html 설정 덕분에 /c/xxx 같은 주소로 새로고침해도 이 앱이 열린다
export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'home', component: ChatView },
    { path: '/c/:id', name: 'chat', component: ChatView },
    { path: '/knowledge', name: 'knowledge', component: () => import('./views/KnowledgeView.vue') },
    { path: '/admin/logs', name: 'logs', component: () => import('./views/AdminLogsView.vue') },
    { path: '/:pathMatch(.*)*', redirect: '/' },
  ],
})
