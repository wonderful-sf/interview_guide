import { test as base } from '@playwright/test';

export { expect } from '@playwright/test';

// 只用于旧业务接口本身被替换的测试，与真实认证场景分开。
export const test = base.extend({
  page: async ({ page }, use) => {
    await page.route('**/api/auth/session', route => route.fulfill({ json: {
      code: 200, message: 'success', data: {
        account: { id: 1, username: 'mock_candidate', role: 'CANDIDATE' },
        csrfToken: 'mock-csrf', sharedWorkspaceEnabled: true,
      },
    } }));
    await use(page);
  },
});
