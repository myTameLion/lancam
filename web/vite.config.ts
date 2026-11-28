/// <reference types="vitest/config" />
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// LanCam 观众端构建配置
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      // 开发代理：HTTP 接口与 WS 信令均指向本地 server（默认 8080）
      '/api': { target: 'http://localhost:8080', changeOrigin: true },
      '/ws': { target: 'ws://localhost:8080', ws: true },
    },
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
  },
  test: {
    // 纯函数单元测试：无浏览器依赖（Node 环境）
    environment: 'node',
    include: ['src/**/*.test.ts'],
  },
})
