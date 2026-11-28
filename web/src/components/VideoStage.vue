<script setup lang="ts">
import { computed, ref } from 'vue'
import { store } from '../lib/store'
import PairCard from './PairCard.vue'

// 主视频区：全部机位 video 常驻 DOM（解码热态），激活机位显示、其余 CSS 隐藏（D-010）
const hasCameras = computed(() => store.s.cameras.length > 0)
const stageEl = ref<HTMLDivElement | null>(null)

function toggleFit(): void {
  store.s.fit = store.s.fit === 'contain' ? 'cover' : 'contain'
}

function fullscreen(): void {
  const el = stageEl.value
  if (el && !document.fullscreenElement) {
    void el.requestFullscreen().catch(() => {
      /* 用户拒绝或不支持 */
    })
  } else if (document.fullscreenElement) {
    void document.exitFullscreen().catch(() => {})
  }
}
</script>

<template>
  <div ref="stageEl" class="stage">
    <template v-if="hasCameras">
      <div
        v-for="cam in store.s.cameras"
        :key="cam.id"
        v-show="cam.id === store.s.activeId"
        class="cam-wrap"
      >
        <video
          :ref="(el) => store.bindVideo(cam.id, el)"
          class="stage-video"
          :data-fit="store.s.fit"
          autoplay
          muted
          playsinline
        ></video>
        <div v-if="!cam.playing" class="play-overlay" @click="store.manualPlay(cam.id)">
          <span class="play-ico" aria-hidden="true"></span>
          <span>点击开始</span>
        </div>
      </div>

      <div class="stage-tools">
        <button class="mini-btn" @click="toggleFit">
          {{ store.s.fit === 'contain' ? '适应窗口' : '填充窗口' }}
        </button>
        <button class="mini-btn" @click="fullscreen">全屏</button>
      </div>

      <div v-if="store.s.signal !== 'online'" class="stage-veil">信令 {{ store.s.signal === 'fatal' ? '已终止' : '重连中' }}…</div>
    </template>

    <!-- 配对态：未连接机位时主画面显示配对卡片 -->
    <PairCard v-else />
  </div>
</template>
