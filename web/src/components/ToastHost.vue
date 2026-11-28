<script setup lang="ts">
import { store } from '../lib/store'

// Toast：control-ack 成功绿 / 失败红（F-PLAY-05）
</script>

<template>
  <div class="toast-host">
    <div v-for="t in store.s.toasts" :key="t.id" class="toast" :class="t.ok ? 'ok' : 'bad'">
      {{ t.text }}
    </div>
  </div>
</template>
