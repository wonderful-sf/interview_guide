import { defineConfig, devices } from '@playwright/test';

// 仅指向隔离后端18090；也可显式指定隔离Nginx地址测试容器线路。
const externalURL = process.env.ACCEPTANCE_TEST_BASE_URL;
export default defineConfig({
  testDir: './e2e',
  testMatch: [ 'knowledgebase-async.spec.ts', 'knowledgebase-questionbank.spec.ts',
    'rag-chat.spec.ts', 'rag-stream.spec.ts', 'llm-provider.spec.ts', 'schedule-filters.spec.ts',
    'schedule-parse.spec.ts', 'nonvoice-boundary.spec.ts'],
  workers: 1, timeout: 60_000, reporter: 'list',
  outputDir: 'test-results/acceptance',
  // 解析器测试动态导入/src模块，仅适用于Vite；生产Nginx执行业务与页面流程。
  testIgnore: externalURL ? ['rag-stream.spec.ts'] : [],
  use: { ...devices['Desktop Chrome'], channel: 'msedge', baseURL: externalURL || 'http://127.0.0.1:4190',
    screenshot: 'only-on-failure', trace: 'retain-on-failure' },
  webServer: externalURL ? undefined : {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4190 --strictPort',
    url: 'http://127.0.0.1:4190', reuseExistingServer: false,
    env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:18090' },
  },
});
