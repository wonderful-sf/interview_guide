import { defineConfig, devices } from '@playwright/test';

// 仅指向隔离 PostgreSQL/Redis/MinIO 的 KnowledgeBaseBrowserTestServer。
export default defineConfig({
  testDir: './e2e',
  testMatch: process.env.KB_ASYNC_BROWSER === 'true' ? 'knowledgebase-async.spec.ts' : 'knowledgebase-flow.spec.ts',
  timeout: 60_000,
  workers: 1,
  reporter: 'list',
  use: {
    ...devices['Desktop Chrome'],
    baseURL: 'http://127.0.0.1:4190',
    channel: 'msedge',
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  webServer: {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4190 --strictPort',
    url: 'http://127.0.0.1:4190',
    env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:18090' },
    reuseExistingServer: false,
    timeout: 60_000,
  },
});
