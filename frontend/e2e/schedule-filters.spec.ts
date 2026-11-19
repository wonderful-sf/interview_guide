import { randomUUID } from 'node:crypto';
import { test, expect } from '../test-support/real-candidate';
import type { APIRequestContext, Page } from '@playwright/test';

// 使用真实开发后端和 PostgreSQL；每个用例只修改、清理自己创建的日程。
// 启动后端后执行：pnpm exec playwright test --config playwright.schedule.config.ts
test.describe.configure({ mode: 'serial' });
const api = '/api/interview-schedule';
const start = '2041-06-01T09:00:00';
const end = '2041-06-01T17:00:00';
let records: { id: number; companyName: string }[];

async function list(request: APIRequestContext, params: Record<string, string> = {}) {
  const response = await request.get(api, { params });
  const result = await response.json();
  expect(result.code).toBe(200);
  return result.data as { id: number; status: string; interviewTime: string }[];
}

async function applyRange(page: Page, status = 'PENDING') {
  await page.getByLabel('面试状态').selectOption(status);
  await page.getByLabel('开始时间').fill(start.slice(0, 16));
  await page.getByLabel('结束时间').fill(end.slice(0, 16));
  await page.getByRole('button', { name: '查询', exact: true }).click();
  await expect(page.getByRole('status', { name: '正在加载日程' })).toBeHidden();
}

test.beforeEach(async ({ request }) => {
  records = [];
  const prefix = `筛选测试-${randomUUID().slice(0, 8)}`;
  for (const [index, time] of [start, end, '2041-06-01T12:00:00', '2041-06-02T09:00:00'].entries()) {
    const response = await request.post(api, { data: {
      companyName: `${prefix}-${index}`, position: 'Java后端', interviewTime: time,
      interviewType: 'VIDEO', roundNumber: 1, notes: '自动化测试，完成后清理',
    } });
    const result = await response.json();
    expect(result.code).toBe(200);
    records.push(result.data);
  }
  const response = await request.patch(`${api}/${records[2].id}/status`, { params: { status: 'COMPLETED' } });
  expect((await response.json()).code).toBe(200);
});

test.afterEach(async ({ request }) => {
  for (const record of records) {
    const response = await request.delete(`${api}/${record.id}`);
    const result = await response.json();
    expect([200, 9001]).toContain(result.code);
  }
});

test('真实接口支持 AND 组合、单边时间、包含边界和错误参数', async ({ request }) => {
  const ours = (rows: { id: number }[]) => rows.filter(row => records.some(record => record.id === row.id)).map(row => row.id);
  expect(ours(await list(request))).toHaveLength(4);
  expect(ours(await list(request, { status: 'COMPLETED' }))).toEqual([records[2].id]);
  expect(ours(await list(request, { start, end }))).toEqual([records[0].id, records[2].id, records[1].id]);
  expect(ours(await list(request, { status: 'PENDING', start, end }))).toEqual([records[0].id, records[1].id]);
  expect(ours(await list(request, { start: end }))).toEqual([records[1].id, records[3].id]);
  expect(ours(await list(request, { end: start }))).toEqual([records[0].id]);
  expect(ours(await list(request, { start, end: start }))).toEqual([records[0].id]);
  for (const params of [{ start: end, end: start }, { status: 'INVALID' }, { start: 'abc' }]) {
    const response = await request.get(api, { params });
    expect((await response.json()).code).toBe(400);
  }
});

test('错误码区分接口不存在、方法不支持和日程不存在', async ({ request }) => {
  const missingResource = await request.get('/api/error-code-test-missing-resource');
  expect(missingResource.status()).toBe(200);
  expect((await missingResource.json()).code).toBe(404);

  const wrongMethod = await request.patch(api);
  expect(wrongMethod.status()).toBe(200);
  expect((await wrongMethod.json()).code).toBe(405);

  // 删除本测试自己的记录，确定后续使用的是不存在的 ID。
  const id = records[0].id;
  const deleted = await request.delete(`${api}/${id}`);
  expect((await deleted.json()).code).toBe(200);

  const responses = [
    await request.get(`${api}/${id}`),
    await request.put(`${api}/${id}`, { data: {
      companyName: '不存在日程测试', position: 'Java后端', interviewTime: start,
    } }),
    await request.delete(`${api}/${id}`),
    await request.patch(`${api}/${id}/status`, { params: { status: 'PENDING' } }),
  ];
  for (const response of responses) {
    expect(response.status()).toBe(200);
    const result = await response.json();
    expect(result.code).toBe(9001);
    expect(result.data).toBeNull();
  }
});

test('页面筛选、范围校验、无结果、重置及查询失败后恢复', async ({ page }) => {
  await page.goto('/interview-schedule');
  await page.getByRole('button', { name: '列表', exact: true }).click();
  await applyRange(page);
  await expect(page.getByRole('heading', { name: records[0].companyName, exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: records[1].companyName, exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: records[2].companyName, exact: true })).toBeHidden();
  await expect(page.getByRole('heading', { name: records[3].companyName, exact: true })).toBeHidden();

  await page.getByLabel('开始时间').fill('2041-06-02T09:00');
  await page.getByRole('button', { name: '查询', exact: true }).click();
  await expect(page.getByRole('alert')).toHaveText('开始时间不能晚于结束时间');
  await page.getByRole('button', { name: '重置', exact: true }).click();
  await expect(page.getByLabel('面试状态')).toHaveValue('');
  await expect(page.getByLabel('开始时间')).toHaveValue('');
  await expect(page.getByRole('heading', { name: records[3].companyName, exact: true })).toBeVisible();

  await applyRange(page, 'RESCHEDULED');
  await expect(page.getByText('没有符合条件的日程', { exact: true })).toBeVisible();
  await page.route('**/api/interview-schedule?*', async route => {
    await route.fulfill({ json: { code: 503, message: '测试查询失败', data: null } });
  }, { times: 1 });
  await applyRange(page);
  await expect(page.getByRole('alert')).toContainText('测试查询失败');
  await expect(page.getByLabel('面试状态')).toBeVisible();
  await page.getByRole('button', { name: '重试查询' }).click();
  await expect(page.getByRole('heading', { name: records[0].companyName, exact: true })).toBeVisible();
});

test('新增、编辑、删除和状态修改之后保留当前筛选条件', async ({ page }) => {
  await page.goto('/interview-schedule');
  await page.getByRole('button', { name: '列表', exact: true }).click();
  await applyRange(page);

  await page.getByRole('button', { name: '标记为已完成', exact: true }).first().click();
  await expect(page.getByRole('heading', { name: records[0].companyName, exact: true })).toBeHidden();
  await expect(page.getByLabel('面试状态')).toHaveValue('PENDING');
  await expect(page.getByRole('heading', { name: records[2].companyName, exact: true })).toBeHidden();

  await page.getByTitle('编辑', { exact: true }).click();
  const form = page.locator('form').filter({ has: page.locator('input[type="number"]') });
  await form.locator('input[type="text"]').first().fill(`${records[1].companyName}-已编辑`);
  await form.locator('button[type="submit"]').click();
  await expect(page.getByRole('heading', { name: `${records[1].companyName}-已编辑`, exact: true })).toBeVisible();
  await expect(page.getByLabel('开始时间')).toHaveValue(start.slice(0, 16));

  await page.getByTitle('删除', { exact: true }).click();
  await page.getByRole('button', { name: '确定', exact: true }).click();
  await expect(page.getByText('没有符合条件的日程', { exact: true })).toBeVisible();
  await expect(page.getByLabel('结束时间')).toHaveValue(end.slice(0, 16));

  await page.getByRole('button', { name: '添加面试', exact: true }).click();
  await page.getByText('手动输入', { exact: true }).click();
  const createForm = page.locator('form').filter({ has: page.locator('input[type="number"]') });
  const newCompany = `${records[0].companyName}-新增`;
  await createForm.locator('input[type="text"]').nth(0).fill(newCompany);
  await createForm.locator('input[type="text"]').nth(1).fill('Java后端');
  await createForm.locator('input[type="datetime-local"]').fill('2041-06-01T10:00');
  const creation = page.waitForResponse(response => response.url().endsWith(api) && response.request().method() === 'POST');
  await createForm.locator('button[type="submit"]').click();
  const created = await (await creation).json();
  records.push(created.data);
  await expect(page.getByRole('heading', { name: newCompany, exact: true })).toBeVisible();
  await expect(page.getByLabel('面试状态')).toHaveValue('PENDING');
  await expect(page.getByRole('heading', { name: records[3].companyName, exact: true })).toBeHidden();
});

test('重置后较晚返回的旧查询不能覆盖新结果', async ({ page }) => {
  await page.goto('/interview-schedule');
  await page.getByRole('button', { name: '列表', exact: true }).click();
  await expect(page.getByRole('heading', { name: records[0].companyName, exact: true })).toBeVisible();

  let release!: () => void;
  let signalStarted!: () => void;
  const gate = new Promise<void>(resolve => { release = resolve; });
  const started = new Promise<void>(resolve => { signalStarted = resolve; });
  let signalFinished!: () => void;
  const finished = new Promise<void>(resolve => { signalFinished = resolve; });
  await page.route('**/api/interview-schedule?status=COMPLETED', async route => {
    const response = await route.fetch();
    signalStarted();
    await gate;
    await route.fulfill({ response });
    signalFinished();
  }, { times: 1 });

  await page.getByLabel('面试状态').selectOption('COMPLETED');
  await page.getByRole('button', { name: '查询', exact: true }).click();
  await started;
  await page.getByRole('button', { name: '重置', exact: true }).click();
  await expect(page.getByRole('heading', { name: records[0].companyName, exact: true })).toBeVisible();
  release();
  await finished;
  await expect(page.getByLabel('面试状态')).toHaveValue('');
  await expect(page.getByRole('heading', { name: records[0].companyName, exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: records[3].companyName, exact: true })).toBeVisible();
});
