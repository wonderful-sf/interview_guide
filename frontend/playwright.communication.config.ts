import { defineConfig } from '@playwright/test';

const backend = process.env.HIREU_TEST_API;
if (!backend) throw new Error('Set HIREU_TEST_API to the isolated HireU backend.');

export default defineConfig({
  testDir: './tests',
  testMatch: 'hireu-communication.integration.spec.ts',
  workers: 1,
  timeout: 30_000,
  reporter: 'list',
  outputDir: 'test-results/hireu-communication-integration',
  use: { baseURL: backend },
});
