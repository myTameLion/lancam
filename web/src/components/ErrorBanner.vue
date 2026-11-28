<script setup lang="ts">
import { store } from '../lib/store'

// 错误横幅：信令断连重连中 / ICE 2002 指引 / 服务器 error（code+message）/ 配对失败
</script>

<template>
  <div class="banner-stack">
    <div v-for="b in store.s.banners" :key="b.id" class="banner" :class="'k-' + b.kind">
      <div class="banner-body">
        <b>{{ b.text }}</b>
        <span v-if="b.detail">{{ b.detail }}</span>
      </div>
      <button v-if="b.dismissible" class="banner-close" aria-label="关闭" @click="store.dismissBanner(b.id)">×</button>
    </div>
  </div>
</template>
