import { defineConfig, devices } from '@playwright/test';

// 仅用于隔离的 PostgreSQL/Redis + InterviewBrowserTestServer，不能指向日常业务后端。
export default defineConfig({
  testDir: './e2e',
  testMatch: 'text-interview-flow.spec.ts',
  timeout: 60_000,
  workers: 1,
  reporter: 'list',
  use: {
    ...devices['Desktop Chrome'],
    baseURL: 'http://127.0.0.1:4189',
    channel: process.env.INTERVIEW_TEST_BROWSER_CHANNEL,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  webServer: {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4189 --strictPort',
    url: 'http://127.0.0.1:4189',
    env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:18089' },
    reuseExistingServer: false,
    timeout: 60_000,
  },
});
