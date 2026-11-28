import { defineConfig } from 'vitest/config';

// 测试统一走 port 0 随机端口，可安全并行
export default defineConfig({
  test: {
    environment: 'node',
    include: ['tests/**/*.test.ts'],
    testTimeout: 10000,
    hookTimeout: 10000,
  },
});
