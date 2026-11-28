<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watchEffect } from 'vue'
import { store } from '../lib/store'
import { drawCurve } from '../lib/chart'
import { THERMAL_TEXT, fmtBitrate, fmtNum } from '../lib/format'

// 统计面板（F-PLAY-03）：本地 getStats 数值 + 发布者信令 stats 合并 + 60s 迷你曲线
const active = computed(() => store.activeCam())
const bitCanvas = ref<HTMLCanvasElement | null>(null)
const fpsCanvas = ref<HTMLCanvasElement | null>(null)

function redraw(): void {
  const cam = active.value
  drawCurve(bitCanvas.value, cam ? cam.history.map((p) => p.bitrateBps) : [], {
    color: '#4c8dff',
    fillTop: 'rgba(76,141,255,0.32)',
  })
  drawCurve(fpsCanvas.value, cam ? cam.history.map((p) => p.fps) : [], {
    color: '#3ddc97',
    fillTop: 'rgba(61,220,151,0.28)',
  })
}

// 依赖收集：激活机位 / 历史样本 / canvas 挂载变化时重绘
watchEffect(() => {
  void active.value?.id
  void active.value?.history.map((p) => p.t)
  void bitCanvas.value
  void fpsCanvas.value
  redraw()
})

onMounted(() => window.addEventListener('resize', redraw))
onBeforeUnmount(() => window.removeEventListener('resize', redraw))

const thermalText = computed(() => {
  const t = active.value?.pubStats?.thermal
  return t ? (THERMAL_TEXT[t] ?? t) : '—'
})
</script>

<template>
  <div class="stats-panel">
    <div class="panel-title">统计 · {{ active?.name ?? '未选择机位' }}</div>

    <template v-if="active">
      <div class="stats-grid">
        <div class="srow"><span>码率</span><b class="mono">{{ fmtBitrate(active.localStats?.bitrateBps ?? null) }}</b></div>
        <div class="srow"><span>帧率</span><b class="mono">{{ fmtNum(active.localStats?.fps ?? null, 'fps') }}</b></div>
        <div class="srow"><span>RTT</span><b class="mono">{{ fmtNum(active.localStats?.rttMs ?? null, 'ms') }}</b></div>
        <div class="srow"><span>丢包</span><b class="mono">{{ fmtNum(active.localStats?.packetsLost ?? null) }}</b></div>
        <div class="srow"><span>抖动 jitter</span><b class="mono">{{ fmtNum(active.localStats?.jitterMs ?? null, 'ms') }}</b></div>
        <div class="srow"><span>E2E 估算</span><b class="mono">{{ fmtNum(active.localStats?.e2eEstimateMs ?? null, 'ms') }}</b></div>
        <div class="srow"><span>分辨率</span><b class="mono">
          {{ active.localStats?.width && active.localStats?.height ? `${active.localStats.width}×${active.localStats.height}` : '—' }}
        </b></div>
        <div class="srow"><span>连接状态</span><b class="mono">{{ active.connState }}</b></div>
      </div>

      <div class="sub-title">发布者端（信令 stats）</div>
      <div class="stats-grid">
        <div class="srow"><span>编码帧率 encFps</span><b class="mono">{{ fmtNum(active.pubStats?.encFps ?? null, 'fps') }}</b></div>
        <div class="srow"><span>编码耗时</span><b class="mono">{{ fmtNum(active.pubStats?.encodeMs ?? null, 'ms') }}</b></div>
        <div class="srow"><span>信令码率</span><b class="mono">{{ fmtBitrate(active.pubStats?.bitrateBps ?? null) }}</b></div>
        <div class="srow"><span>电量</span><b class="mono">
          {{ active.pubStats?.batteryPct != null ? `${Math.round(active.pubStats.batteryPct)}%` : '—' }}
        </b></div>
        <div class="srow"><span>发热</span><b class="mono">{{ thermalText }}</b></div>
      </div>

      <div class="chart-block">
        <div class="chart-label">码率（60s）</div>
        <canvas ref="bitCanvas" class="chart-canvas"></canvas>
      </div>
      <div class="chart-block">
        <div class="chart-label">帧率（60s）</div>
        <canvas ref="fpsCanvas" class="chart-canvas"></canvas>
      </div>
    </template>

    <div v-else class="stats-empty">暂无机位统计数据</div>
  </div>
</template>
