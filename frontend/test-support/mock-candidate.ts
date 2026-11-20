import { test as base, type Route } from '@playwright/test';

export { expect } from '@playwright/test';

// 只用于旧业务接口本身被替换的测试，与真实认证场景分开。
export function mockSession(route: Route, role: 'ADMIN' | 'CANDIDATE') {
  return route.fulfill({ json: {
      code: 200, message: 'success', data: {
        account: { id: 1, username: 'mock_account', nickname: 'Mock Account', role, avatarUrl: null },
        csrfToken: 'mock-csrf', sharedWorkspaceEnabled: true,
      },
  } });
}

export const test = base.extend<{ mockRole: 'ADMIN' | 'CANDIDATE' }>({
  mockRole: ['CANDIDATE', { option: true }],
  page: async ({ page, mockRole }, use) => {
    await page.route('**/api/auth/session', route => mockSession(route, mockRole));
    await use(page);
  },
});
