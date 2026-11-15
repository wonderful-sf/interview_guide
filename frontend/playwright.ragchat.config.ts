import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './e2e', testMatch: 'rag-chat.spec.ts', workers: 1, timeout: 60_000,
  use: { ...devices['Desktop Chrome'], channel: 'msedge', baseURL: 'http://127.0.0.1:4190',
    screenshot: 'only-on-failure', trace: 'retain-on-failure' },
  webServer: {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4190 --strictPort',
    url: 'http://127.0.0.1:4190', reuseExistingServer: false,
    env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:18090' },
  },
});
