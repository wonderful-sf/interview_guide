import { defineConfig, devices } from '@playwright/test';

// SCHEDULE_TEST_BASE_URL=http://localhost 时，直接验证 Docker 的前端和 Nginx 代理。
const externalURL = process.env.SCHEDULE_TEST_BASE_URL;

export default defineConfig({
  testDir: './e2e',
  testMatch: /schedule-(filters|parse)\.spec\.ts/,
  timeout: 45_000,
  workers: 1,
  reporter: 'list',
  use: {
    ...devices['Desktop Chrome'],
    baseURL: externalURL || 'http://127.0.0.1:4173',
    channel: process.env.SCHEDULE_TEST_BROWSER_CHANNEL,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  webServer: externalURL ? undefined : {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4173 --strictPort',
    url: 'http://127.0.0.1:4173',
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
  },
});
