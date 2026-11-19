import { test, expect } from '../test-support/real-candidate';
import { type APIRequestContext } from '@playwright/test';

let api: APIRequestContext;
let ids: string[] = [];
test.beforeAll(async ({ playwright }) => {
  api = await playwright.request.newContext({ baseURL: 'http://127.0.0.1:18089' });
});
test.beforeEach(async ({ page }) => {
  // 语音模块尚未重写；文字面试、简历与 Skills 请求全部经过真实后端。
  await page.route('**/api/voice-interview/**', route => route.fulfill({ json: { code: 200, data: [], message: '成功' } }));
});
test.afterEach(async () => {
  for (const id of ids) await api.delete(`/api/interview/sessions/${id}`);
  ids = [];
});
test.afterAll(async () => { await api.dispose(); });

test('预设方向、草稿刷新恢复、完成十二题、异步报告、PDF及删除', async ({ page }) => {
  await page.goto('/interview-hub');
  await expect(page.getByRole('button', { name: 'Java 后端开发', exact: true })).toBeVisible();
  const created = page.waitForResponse(r => r.url().endsWith('/api/interview/sessions') && r.request().method() === 'POST');
  await page.getByRole('button', { name: '开始文字面试' }).click();
  const session = (await (await created).json()).data;
  ids.push(session.sessionId);
  expect(session.totalQuestions).toBe(12);
  await expect(page.getByRole('textbox')).toBeVisible();
  await api.put(`/api/interview/sessions/${session.sessionId}/answers`, { data: { questionIndex: 0, answer: '已持久化的草稿' } });
  await page.reload();
  await expect(page.getByRole('textbox')).toHaveValue('已持久化的草稿');
  for (let i = 0; i < session.totalQuestions; i++) {
    await expect(page.getByText(`题目 ${i + 1} / 12`, { exact: true })).toBeVisible();
    await page.getByRole('textbox').fill(`第${i + 1}题：通过数据库事务保证原子性，并正确回滚异常。`);
    await page.getByRole('button', { name: '提交', exact: true }).click();
  }
  await expect(page).toHaveURL(/\/interviews$/);
  await page.goto(`/interviews/${session.sessionId}`);
  await expect(page.getByText('正在生成评估报告，完成后会自动更新。')).toBeVisible();
  await expect(page.getByText('表现稳定，继续练习', { exact: true })).toBeVisible({ timeout: 20_000 });
  await page.screenshot({ path: '../app/target/text-interview-report-page.png', fullPage: true });
  await page.goto('/interviews');
  const row = page.getByRole('row').filter({ hasText: session.sessionId.slice(-8) });
  await expect(row.getByTitle('导出PDF')).toBeVisible();
  const download = page.waitForEvent('download');
  await row.getByTitle('导出PDF').click();
  expect((await download).suggestedFilename()).toMatch(/\.pdf$/);
  await row.getByTitle('删除', { exact: true }).click();
  await page.getByRole('button', { name: '确定删除', exact: true }).click();
  await expect(row).toHaveCount(0);
  ids = [];
});

test('JD结构化解析、自定义出题、提前交卷按未答零分展示', async ({ page }) => {
  await page.goto('/interview-hub');
  await page.getByRole('button', { name: '自定义 JD' }).click();
  await page.getByPlaceholder('粘贴目标岗位的职位描述（JD），至少 50 字...')
    .fill('要求熟悉Java、Spring Boot、MySQL数据库事务、索引优化、Redis缓存设计，具有后端项目经验，能够分析并解决高并发问题。');
  await page.getByRole('button', { name: '解析面试方向' }).click();
  await expect(page.getByText('MySQL(CORE)', { exact: true })).toBeVisible();
  const created = page.waitForResponse(r => r.url().endsWith('/api/interview/sessions') && r.request().method() === 'POST');
  await page.getByRole('button', { name: '开始文字面试' }).click();
  const session = (await (await created).json()).data; ids.push(session.sessionId);
  await page.getByRole('button', { name: '提前交卷', exact: true }).click();
  await page.getByRole('button', { name: '确定交卷', exact: true }).click();
  await expect(page).toHaveURL(/\/interviews$/);
  await expect.poll(async () => (await (await api.get(`/api/interview/sessions/${session.sessionId}/details`)).json()).data.evaluateStatus,
    { timeout: 20_000 }).toBe('COMPLETED');
  await page.goto(`/interviews/${session.sessionId}`);
  await expect(page.getByText('未作答，计0分。').first()).toBeVisible();
  const detail = (await (await api.get(`/api/interview/sessions/${session.sessionId}/details`)).json()).data;
  expect(detail.overallScore).toBe(0);
});

