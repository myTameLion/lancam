import { createRouter, createWebHistory } from 'vue-router'
import HomeView from './views/HomeView.vue'
import TimerView from './views/TimerView.vue'

export const router = createRouter({
  history: createWebHistory(), // server 对未知路径回退 index.html（契约 http.static）
  routes: [
    { path: '/', name: 'home', component: HomeView },
    // 延迟校准毫秒计时器页（F-STAT-02）
    { path: '/timer', name: 'timer', component: TimerView },
    { path: '/:pathMatch(.*)*', redirect: '/' },
  ],
})
