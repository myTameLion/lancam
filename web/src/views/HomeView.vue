<script setup lang="ts">
import { computed } from 'vue'
import { store } from '../lib/store'
import ErrorBanner from '../components/ErrorBanner.vue'
import VideoStage from '../components/VideoStage.vue'
import StatsPanel from '../components/StatsPanel.vue'
import CameraStrip from '../components/CameraStrip.vue'
import ControlBar from '../components/ControlBar.vue'
import ToastHost from '../components/ToastHost.vue'

// 主页面（F-PLAY-01~06）：顶部状态栏 → 主视频区 + 统计侧栏 → 机位条 + 控制条
const signalText = computed(() => {
  switch (store.s.signal) {
    case 'online':
      return '信令正常'
    case 'connecting':
      return '连接中…'
    case 'reconnecting':
      return '重连中…'
    case 'fatal':
      return '连接终止'
  }
})

const signalCls = computed(() =>
  store.s.signal === 'online' ? 'ok' : store.s.signal === 'fatal' ? 'off' : 'warn',
)

const healthText = computed(() => {
  if (store.s.healthError) return '服务器不可达'
  const h = store.s.health
  if (!h) return '健康检查中…'
  return `v${h.version} · 发布者 ${h.pubCount}/8 · 观众 ${h.viewerCount}/4`
})
</script>

<template>
  <div class="app-shell">
    <header class="topbar">
      <div class="brand">LanCam<span class="sub">观众端</span></div>
      <div class="top-status">
        <span class="dot" :class="signalCls"></span>
        <span>{{ signalText }}</span>
        <span class="sep">·</span>
        <span class="dot" :class="store.s.healthError ? 'off' : 'ok'"></span>
        <span>{{ healthText }}</span>
      </div>
      <div class="top-actions">
        <router-link to="/timer" class="mini-btn">延迟校准</router-link>
        <button class="mini-btn" @click="store.s.sidebarOpen = !store.s.sidebarOpen">
          {{ store.s.sidebarOpen ? '收起统计' : '展开统计' }}
        </button>
      </div>
    </header>

    <ErrorBanner />

    <div class="main-row">
      <VideoStage class="stage-col" />
      <aside v-show="store.s.sidebarOpen" class="side">
        <StatsPanel />
      </aside>
    </div>

    <div class="bottom-area">
      <CameraStrip />
      <ControlBar />
    </div>

    <ToastHost />
  </div>
</template>
