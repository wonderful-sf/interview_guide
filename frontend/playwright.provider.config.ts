import { defineConfig, devices } from '@playwright/test';

const webPort = process.env.HIREU_TEST_WEB_PORT ?? '4190';
const url = 'http://127.0.0.1:' + webPort;

// KnowledgeBaseBrowserTestServer，三个隔离依赖及本地模型HTTP替身。
export default defineConfig({
  testDir: './e2e', testMatch: 'llm-provider.spec.ts', timeout: 60_000, workers: 1, reporter: 'list',
  use: { ...devices['Desktop Chrome'], baseURL: url, channel: 'msedge', screenshot: 'only-on-failure', trace: 'retain-on-failure' },
  webServer: {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port ' + webPort + ' --strictPort',
    url, env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:18090' }, reuseExistingServer: false, timeout: 60_000,
  },
});
