import { adminTest as test, expect } from '../test-support/real-candidate';

test('真实上传后台向量化、重复文件状态、管理页重做与问答入口', async ({ page }) => {
  const tag = `kb-browser-async-${Date.now()}`;
  const buffer = Buffer.from(`Java事务保证数据一致性。${tag}`);
  const ids = new Set<number>();
  let statusQueries = 0;
  page.on('request', req => {
    if (/\/api\/knowledgebase\/\d+$/.test(req.url()) && req.method() === 'GET') statusQueries++;
  });
  page.on('response', async res => {
    if (res.url().endsWith('/api/knowledgebase/upload')) {
      const data = await res.json();
      if (data.data?.knowledgeBase?.id) ids.add(data.data.knowledgeBase.id);
    }
  });
  try {
    await page.goto('/knowledgebase/upload');
    await page.locator('input[type=file]').setInputFiles({ name: `${tag}.txt`, mimeType: 'text/plain', buffer });
    await page.getByLabel(`${tag}.txt的名称`).fill(tag);
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    await expect(page.getByText(/^(等待向量化|向量化中)$/)).toBeVisible();
    await expect(page.getByText('已完成', { exact: true })).toBeVisible({ timeout: 15_000 });
    expect(statusQueries).toBeGreaterThan(0);
    await page.locator('input[type=file]').setInputFiles({ name: `${tag}-duplicate.txt`, mimeType: 'text/plain', buffer });
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    await expect(page.getByText('已存在', { exact: true })).toBeVisible();
    await expect(page.getByText('已完成', { exact: true })).toHaveCount(2);
    await expect(page.getByText('向量化失败', { exact: true })).toHaveCount(0);
    await page.getByRole('button', { name: '返回知识库', exact: true }).click();
    const row = page.getByRole('article').filter({ has: page.getByText(tag, { exact: true }) });
    await expect(row).toHaveCount(1);
    await expect(row).toContainText('已完成');
    await expect(page.getByRole('button', { name: '问答助手', exact: true })).toBeEnabled();
    const requeued = page.waitForResponse(res => /\/revectorize$/.test(res.url()));
    await row.getByRole('button', { name: '重新向量化' }).click();
    expect((await (await requeued).json()).code).toBe(200);
    await expect(row).toContainText(/等待向量化|向量化中/);
    await expect(row).toContainText('已完成', { timeout: 15_000 });
  } finally {
    for (const id of ids) await page.request.delete(`/api/knowledgebase/${id}`);
  }
});

test('模型失败后显示失败并通过按钮重新向量化', async ({ page }) => {
  const tag = `kb-browser-failure-${Date.now()}`;
  let id: number | undefined;
  try {
    await page.goto('/knowledgebase/upload');
    await page.locator('input[type=file]').setInputFiles({
      name: `${tag}.txt`, mimeType: 'text/plain', buffer: Buffer.from(`模拟向量服务失败。${tag}`),
    });
    const uploaded = page.waitForResponse(res => res.url().endsWith('/api/knowledgebase/upload'));
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    id = (await (await uploaded).json()).data.knowledgeBase.id;
    await expect(page.getByText('向量化失败', { exact: true })).toBeVisible({ timeout: 20_000 });
    await page.request.post('http://127.0.0.1:18091/test/succeed');
    await page.getByRole('button', { name: '重新向量化', exact: true }).click();
    await expect(page.getByText('已完成', { exact: true })).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('向量化失败', { exact: true })).toHaveCount(0);
  } finally {
    if (id) await page.request.delete(`/api/knowledgebase/${id}`);
  }
});
