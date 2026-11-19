import { defineConfig, devices } from '@playwright/test';

const backend = process.env.HIREU_TEST_API;
if (!backend) throw new Error('Set HIREU_TEST_API to the isolated HireU test backend.');

export default defineConfig({
  testDir: './tests', testMatch: 'hireu-auth.spec.ts', workers: 1,
  use: { ...devices['Desktop Chrome'], channel: 'msedge', baseURL: 'http://127.0.0.1:4189' },
  webServer: {
    command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4189 --strictPort',
    url: 'http://127.0.0.1:4189', timeout: 120_000,
    env: { VITE_API_PROXY_TARGET: backend },
  },
  outputDir: 'test-results/hireu-auth',
});
