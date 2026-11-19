import { test, expect } from '../test-support/real-candidate';
import { readFile } from 'node:fs/promises';

test('真实文档上传、重复上传、分类、搜索、下载和删除，未向量化时不轮询', async ({ page }) => {
  const tag = `kb-browser-${Date.now()}`;
  const text = `# Java事务\nACID和隔离级别\n${tag}`;
  const fixture = (name: string) => ({ name, mimeType: 'text/plain', buffer: Buffer.from(text) });
  const ids = new Set<number>();
  let statusQueries = 0;
  let embeddingRequests = 0;
  page.on('request', req => {
    if (/\/api\/knowledgebase\/\d+$/.test(req.url()) && req.method() === 'GET') statusQueries++;
    if (/revectorize|\/query|embeddings/.test(req.url())) embeddingRequests++;
  });
  page.on('response', async res => {
    if (res.url().endsWith('/api/knowledgebase/upload')) {
      const data = await res.json();
      if (data.data?.knowledgeBase?.id) ids.add(data.data.knowledgeBase.id);
    }
  });
  try {
    await page.goto('/knowledgebase/upload');
    await page.locator('input[type=file]').setInputFiles(fixture(`${tag}.md`));
    await page.getByLabel(`${tag}.md的名称`).fill(tag);
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    await expect(page.getByText('已保存 · 未向量化', { exact: true })).toBeVisible();
    await expect(page.getByText('文档已保存；未开启后台向量化', { exact: true })).toBeVisible();
    await page.locator('input[type=file]').setInputFiles(fixture(`${tag}-duplicate.md`));
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    await expect(page.getByText('已存在', { exact: true })).toBeVisible();
    await expect(page.getByText('已保存 · 未向量化', { exact: true })).toHaveCount(2);
    await page.getByRole('button', { name: '返回知识库', exact: true }).click();
    const row = page.locator('tbody tr').filter({ has: page.getByText(tag, { exact: true }) });
    await expect(row).toHaveCount(1);
    await expect(row).toContainText('未向量化');
    await expect(page.getByRole('button', { name: '问答助手', exact: true })).toBeEnabled();
    await expect(row.getByTitle('重新向量化')).toBeEnabled();
    await row.getByTitle('编辑分类').click();
    await row.locator('input').fill('Java学习');
    await row.getByTitle('保存', { exact: true }).click();
    await expect(row).toContainText('Java学习');
    await page.getByPlaceholder('搜索知识库名称...').fill(tag);
    await expect(page.locator('tbody tr')).toHaveCount(1);
    await page.getByLabel('向量化状态').selectOption('NOT_INDEXED');
    await expect(row).toBeVisible();
    const started = page.waitForEvent('download');
    await row.getByTitle('下载', { exact: true }).click();
    const download = await started;
    expect(download.suggestedFilename()).toBe(`${tag}.md`);
    expect(await readFile((await download.path())!, 'utf8')).toBe(text);
    // 跨过原页面的轮询间隔，确认未创建向量任务时不会继续查询状态。
    await page.waitForTimeout(5500);
    expect(statusQueries).toBe(0);
    expect(embeddingRequests).toBe(0);
    await row.getByTitle('重新向量化').click();
    await expect(page.getByRole('alert')).toHaveText('请先开启 Embedding 和后台向量化配置');
    await row.getByTitle('删除', { exact: true }).click();
    await page.getByRole('button', { name: '确定删除', exact: true }).click();
    await expect(row).toHaveCount(0);
  } finally {
    for (const id of ids) await page.request.delete(`/api/knowledgebase/${id}`);
  }
});

test('空白文档显示解析失败，不伪装保存成功', async ({ page }) => {
  await page.goto('/knowledgebase/upload');
  await page.locator('input[type=file]').setInputFiles({ name: 'blank.txt', mimeType: 'text/plain', buffer: Buffer.from('   \n  ') });
  await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
  await expect(page.getByText('上传失败', { exact: true })).toBeVisible();
  await expect(page.getByText('无法提取正文，请上传含文字的文档；扫描图片需要先进行 OCR', { exact: true })).toBeVisible();
  await expect(page.getByText('已保存 · 未向量化', { exact: true })).toHaveCount(0);
});
