import { defineConfig, devices } from '@playwright/test';

const mockPort = process.env.HIREU_MOCK_WEB_PORT ?? '4173';
const mockUrl = 'http://127.0.0.1:' + mockPort;

export default defineConfig({
  testDir: './e2e',
  // 默认仅运行本地替身测试；真实后端场景使用对应模块/总验收配置。
  testMatch: ['knowledgebase-upload.spec.ts', 'resume-upload.spec.ts', 'upload-proxy.spec.ts', 'rag-stream.spec.ts', 'hireu-workspace.spec.ts', 'hireu-communication.spec.ts'],
  timeout: 30_000,
  workers: 2,
  outputDir: 'test-results/mock',
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  reporter: process.env.CI ? [['html', { open: 'never' }], ['list']] : 'list',
  use: {
    baseURL: mockUrl,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    permissions: ['microphone'],
    launchOptions: {
      args: [
        '--use-fake-ui-for-media-stream',
        '--use-fake-device-for-media-stream',
      ],
    },
  },
  projects: [
    {
      name: 'edge',
      use: { ...devices['Desktop Chrome'], channel: 'msedge' },
    },
  ],
  webServer: {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port ' + mockPort + ' --strictPort',
    url: mockUrl,
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
    env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:1' },
  },
});
