<script setup lang="ts">
import { ref, watchEffect } from 'vue'
import { toDataURL } from 'qrcode'
import { store } from '../lib/store'
import { buildPairUrl } from '../lib/pair'

// 配对态卡片（F-SIG-02）：二维码 + 6 位配对码 + 三步指引 + 网络提示
const qrUrl = ref('')
const pairText = ref('')

watchEffect(async () => {
  const info = store.s.info
  const code = store.s.roomCode
  if (!code || !info || info.lanHints.ipv4.length === 0) {
    qrUrl.value = ''
    return
  }
  const url = buildPairUrl(info.lanHints, code, location.port)
  pairText.value = url
  try {
    qrUrl.value = await toDataURL(url, {
      width: 220,
      margin: 1,
      color: { dark: '#0b0f14', light: '#ffffff' },
    })
  } catch {
    qrUrl.value = ''
  }
})
</script>

<template>
  <div class="pair-card">
    <div class="pair-title">连接手机机位</div>

    <div class="qr-box">
      <img v-if="qrUrl" :src="qrUrl" alt="LanCam 配对二维码" />
      <div v-else class="qr-placeholder">等待服务器信息…</div>
    </div>

    <div class="pair-code">{{ store.s.roomCode ?? '------' }}</div>
    <div class="pair-code-label">6 位配对码（App 也可手动输入）</div>

    <ol class="pair-steps">
      <li>手机安装 LanCam App，并连接到与本机同一 Wi-Fi（建议 5GHz 频段，画面更稳）</li>
      <li>App 扫描上方二维码一键配对，或手动输入服务器地址与配对码</li>
      <li>手机点击"开始推流"，本页将自动出现画面</li>
    </ol>

    <div class="pair-tip">
      网络提示：若始终无法连接，请检查路由器是否开启"AP 隔离/无线隔离"（设备间互不可达），
      或尝试临时关闭本机防火墙。
    </div>
    <div v-if="pairText" class="pair-raw">二维码内容：{{ pairText }}</div>
  </div>
</template>
