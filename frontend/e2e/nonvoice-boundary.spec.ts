import { test, expect } from '../test-support/real-candidate';

test('非语音入口和历史不调用语音API，旧语音链接给出明确提示', async ({ page }) => {
  const voiceRequests: string[] = [];
  page.on('request', request => {
    if (/\/api\/(voice-interview|llm-provider\/voice)/.test(request.url())) voiceRequests.push(request.url());
  });
  await page.goto('/interview-hub');
  await expect(page.getByRole('heading', { name: '模拟面试', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: /语音面试/ })).toBeDisabled();
  await page.goto('/interviews');
  await expect(page.getByRole('heading', { name: '面试记录', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '语音面试', exact: true })).toHaveCount(0);
  await page.goto('/settings');
  await expect(page).toHaveURL(/\/history$/);
  await expect(page.getByRole('link', { name: '模型供应商' })).toHaveCount(0);
  for (const path of ['/voice-interview', '/voice-interview/1/evaluation']) {
    await page.goto(path);
    await expect(page.getByRole('heading', { name: '语音模块暂未开放' })).toBeVisible();
    await expect(page.getByRole('link', { name: '前往文字面试' })).toBeVisible();
  }
  expect(voiceRequests).toEqual([]);
});
