<script setup lang="ts">
import { store } from '../lib/store'

// 机位列表条（F-PLAY-06）：设备名 + 在线指示 + 档位标签 + 延迟 chip；点击切换激活机位
</script>

<template>
  <div class="cam-strip">
    <button
      v-for="cam in store.s.cameras"
      :key="cam.id"
      class="cam-card"
      :class="{ active: cam.id === store.s.activeId, offline: !cam.online }"
      :title="cam.id"
      @click="store.setActive(cam.id)"
    >
      <span class="cam-head">
        <span class="dot" :class="cam.online ? 'ok' : 'off'"></span>
        <span class="cam-name">{{ cam.name }}</span>
        <span v-if="!cam.online" class="chip warn">离线</span>
      </span>
      <span class="cam-chips">
        <span class="chip">档位 {{ cam.tierLabel ?? '—' }}</span>
        <span class="chip">延迟 {{ cam.e2eMs !== null ? `${Math.round(cam.e2eMs)}ms` : '—' }}</span>
      </span>
    </button>
    <div v-if="store.s.cameras.length === 0" class="cam-empty">等待手机端接入…</div>
  </div>
</template>
