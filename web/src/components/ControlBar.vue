<script setup lang="ts">
import { computed } from 'vue'
import { store } from '../lib/store'
import { TIER_LABELS } from '../lib/messages'
import type { TierLabel } from '../lib/messages'
import { TIER_REASON_TEXT } from '../lib/format'

const reasonText = computed(() => {
  const r = active.value?.tierReason
  return r ? (TIER_REASON_TEXT[r] ?? r) : ''
})

// 控制条（F-PLAY-05）：翻转 / 补光 / 变焦 / 档位，仅作用于激活机位
const active = computed(() => store.activeCam())
const disabled = computed(() => !active.value || !active.value.online)

function onZoomInput(e: Event): void {
  const v = Number((e.target as HTMLInputElement).value)
  store.sendZoomThrottled(v) // 拖动节流
}

function onZoomCommit(e: Event): void {
  const v = Number((e.target as HTMLInputElement).value)
  store.setZoom(v) // 停止拖动时确保最终值必达
}

function onTierChange(e: Event): void {
  const v = (e.target as HTMLSelectElement).value as TierLabel
  if (v) store.setTier(v)
}
</script>

<template>
  <div class="control-bar">
    <span class="ctl-target">控制目标：<b>{{ active?.name ?? '未选择机位' }}</b></span>

    <button class="ctl-btn" :disabled="disabled" @click="store.switchCamera()">翻转相机</button>

    <button class="ctl-btn" :class="{ on: store.s.torch }" :disabled="disabled" @click="store.toggleTorch()">
      补光 {{ store.s.torch ? '开' : '关' }}
    </button>

    <label class="ctl-field ctl-zoom">
      <span>变焦 <b class="mono">{{ store.s.zoom.toFixed(1) }}x</b></span>
      <input
        type="range"
        min="1"
        max="10"
        step="0.1"
        :value="store.s.zoom"
        :disabled="disabled"
        @input="onZoomInput"
        @change="onZoomCommit"
      />
    </label>

    <label class="ctl-field">
      <span>档位</span>
      <select :disabled="disabled" :value="active?.tierLabel ?? ''" @change="onTierChange">
        <option value="" disabled>当前档位</option>
        <option v-for="t in TIER_LABELS" :key="t" :value="t">{{ t }}</option>
      </select>
    </label>

    <span v-if="active?.tierLabel" class="ctl-note">
      当前 {{ active.tierLabel }}
      <template v-if="reasonText">（{{ reasonText }}）</template>
    </span>
  </div>
</template>
