import { defineConfig, devices } from '@playwright/test';

// 隔离容器验收：后端关闭Embedding，验证原件管理与非语音页面。
export default defineConfig({
  testDir: './e2e', testMatch: ['knowledgebase-flow.spec.ts', 'nonvoice-boundary.spec.ts'],
  workers: 1, timeout: 60_000, reporter: 'list',
  outputDir: 'test-results/deployment',
  use: { ...devices['Desktop Chrome'], channel: 'msedge',
    baseURL: process.env.DEPLOYMENT_TEST_BASE_URL || 'http://127.0.0.1:18080',
    screenshot: 'only-on-failure', trace: 'retain-on-failure' },
});
