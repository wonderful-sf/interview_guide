import { adminTest as test, expect } from '../test-support/real-candidate';

test('题库手动维护、清空答案、启用归档、AI后台生成与刷新恢复', async ({ page }) => {
  const tag = `questionbank-browser-${Date.now()}`;
  let id: number | undefined;
  try {
    const uploaded = await page.request.post('/api/knowledgebase/upload', {
      multipart: { file: { name: `${tag}.txt`, mimeType: 'text/plain', buffer: Buffer.from(`知识库核心概念和案例。${tag}`) }, name: tag },
    });
    const upload = await uploaded.json();
    expect(upload.code).toBe(200);
    id = upload.data.knowledgeBase.id;
    await expect.poll(async () => (await (await page.request.get(`/api/knowledgebase/${id}`)).json()).data.vectorStatus).toBe('COMPLETED');
    await page.goto(`/knowledgebase-interview/${id}/questions`);
    await expect(page.getByRole('heading', { name: `题库管理 · ${tag}` })).toBeVisible();
    await page.getByRole('button', { name: '手动新增', exact: true }).click();
    await page.getByLabel('面试方向（用于筛选和开始面试）').fill('JVM');
    await page.getByLabel('题干', { exact: true }).fill('手动题需要保留到生成成功');
    await page.getByRole('textbox', { name: '参考答案', exact: true }).fill('旧参考答案');
    await page.getByRole('button', { name: '保存', exact: true }).click();
    await expect(page.getByRole('heading', { name: '手动题需要保留到生成成功', exact: true })).toBeVisible();
    await page.getByTitle('编辑', { exact: true }).click();
    await page.getByRole('textbox', { name: '参考答案', exact: true }).fill('');
    await page.getByRole('button', { name: '保存', exact: true }).click();
    await expect(page.getByRole('heading', { name: '编辑题目', exact: true })).toHaveCount(0);
    await expect.poll(async () => (await (await page.request.get(`/api/knowledgebase/${id}/questions`)).json()).data[0].referenceAnswer).toBeNull();
    await page.getByTitle('启用', { exact: true }).click();
    await expect(page.getByTitle('启用', { exact: true })).toHaveCount(0);
    await page.getByTitle('归档', { exact: true }).click();
    await expect(page.getByTitle('归档', { exact: true })).toHaveCount(0);
    await page.getByRole('button', { name: '生成题目', exact: true }).click();
    await expect(page.getByText(/生成成功后会替换这个知识库的全部旧题/)).toBeVisible();
    await page.getByRole('button', { name: '开始生成', exact: true }).click();
    await expect(page.getByRole('button', { name: '生成中', exact: true })).toBeDisabled();
    await page.reload();
    await expect(page.getByRole('heading', { name: `题库管理 · ${tag}` })).toBeVisible();
    await expect(page.getByRole('heading', { name: /^知识库生成题目\d$/ })).toHaveCount(5, { timeout: 25_000 });
    await expect(page.getByRole('heading', { name: '手动题需要保留到生成成功', exact: true })).toHaveCount(0);
    const generated = (await (await page.request.get(`/api/knowledgebase/${id}/questions`)).json()).data;
    expect(generated).toHaveLength(5);
    expect(generated.every((q: { status: string }) => q.status === 'DRAFT')).toBeTruthy();
    await page.getByTitle('删除', { exact: true }).first().click();
    await page.getByRole('button', { name: /确定删除/ }).click();
    await expect(page.getByRole('heading', { name: /^知识库生成题目\d$/ })).toHaveCount(4);
  } finally {
    if (id) await page.request.delete(`/api/knowledgebase/${id}`);
  }
});
