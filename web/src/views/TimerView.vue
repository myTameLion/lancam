<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { formatTimer } from '../lib/format'

// 延迟校准毫秒计时器（F-STAT-02）：requestAnimationFrame 驱动；
// 点击 = 开始/暂停，双击 = 归零；秒表对拍法测 E2E（玻璃到玻璃）延迟
const elapsed = ref(0)
const running = ref(false)

let base = 0
let mark = 0
let raf = 0

function tick(now: number): void {
  if (running.value) elapsed.value = base + (now - mark)
  raf = requestAnimationFrame(tick)
}

onMounted(() => {
  raf = requestAnimationFrame(tick)
})

onBeforeUnmount(() => {
  cancelAnimationFrame(raf)
})

function toggle(): void {
  if (running.value) {
    base = base + (performance.now() - mark)
    running.value = false
  } else {
    mark = performance.now()
    running.value = true
  }
}

function reset(): void {
  running.value = false
  base = 0
  mark = 0
  elapsed.value = 0
}

const display = computed(() => formatTimer(elapsed.value))
</script>

<template>
  <div class="timer-screen" @click="toggle" @dblclick="reset">
    <div class="timer-hint">
      对拍方法：用另一设备拍摄本屏与被测画面同框，两者计时起点之差即为端到端（玻璃到玻璃）延迟
    </div>
    <div class="timer-digits mono" :class="{ running }">{{ display }}</div>
    <div class="timer-sub">{{ running ? '计时中 · 点击暂停' : '已暂停 · 点击开始' }} · 双击归零</div>
    <router-link to="/" class="timer-back">← 返回播放页</router-link>
  </div>
</template>
