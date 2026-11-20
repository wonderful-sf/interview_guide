import { adminTest as test, expect } from '../test-support/real-candidate';

test('真实上传向量化、连续问答、刷新恢复、改名置顶、取消和删除', async ({ page }) => {
  const tag = `rag-chat-browser-${Date.now()}`;
  let kbId: number | undefined;
  let sessionId: number | undefined;
  try {
    await page.goto('/knowledgebase/upload');
    await page.locator('input[type=file]').setInputFiles({ name: `${tag}.txt`, mimeType: 'text/plain',
      buffer: Buffer.from(`Java事务保证数据一致性。${tag}`) });
    await page.getByLabel(`${tag}.txt的名称`).fill(tag);
    const uploaded = page.waitForResponse(res => res.url().endsWith('/api/knowledgebase/upload'));
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    const uploadResult = await (await uploaded).json();
    expect(uploadResult.code, uploadResult.message).toBe(200);
    kbId = uploadResult.data.knowledgeBase.id;
    await expect(page.getByText('已完成', { exact: true })).toBeVisible({ timeout: 20_000 });
    await page.getByRole('button', { name: '返回知识库', exact: true }).click();
    await page.getByRole('button', { name: '问答助手', exact: true }).click();
    await expect(page.getByRole('heading', { name: '选择知识库', exact: true })).toBeVisible();
    const kb = page.locator('div.cursor-pointer').filter({ has: page.getByText(tag, { exact: true }) });
    await kb.getByRole('checkbox').check();
    await expect(kb.getByRole('checkbox')).toBeChecked();
    const question = page.getByPlaceholder('输入您的问题...');
    await question.fill('事务第一问');
    const created = page.waitForResponse(res => res.url().endsWith('/api/rag-chat/sessions') && res.request().method() === 'POST');
    await page.getByRole('button', { name: '发送', exact: true }).click();
    sessionId = (await (await created).json()).data.id;
    await expect(page.getByRole('button', { name: '停止生成', exact: true })).toBeVisible();
    await expect(page.getByText('参考片段', { exact: false })).toBeVisible({ timeout: 15_000 });
    await expect(question).toBeEnabled();
    await question.fill('事务第二问');
    await page.getByRole('button', { name: '发送', exact: true }).click();
    await expect(question).toBeEnabled({ timeout: 15_000 });
    const detail = async () => (await (await page.request.get(`/api/rag-chat/sessions/${sessionId}`)).json()).data;
    expect((await detail()).messages).toHaveLength(4);
    await page.reload();
    await page.getByText(`${tag} 问答`, { exact: true }).click();
    // 多轮历史包含多条来源尾注，等待最后一条显示，避免严格模式匹配多个节点。
    await expect(page.getByText('参考片段', { exact: false }).last()).toBeVisible();
    await page.locator('[data-virtuoso-scroller="true"]').evaluate(el => { el.scrollTop = 0; });
    await expect(page.getByText('事务第一问', { exact: true })).toBeVisible();
    const sessionRow = page.locator('div.group').filter({ has: page.getByText(`${tag} 问答`, { exact: true }) });
    await sessionRow.getByTitle('编辑标题').click();
    await page.getByPlaceholder('请输入新标题').fill(`${tag}-改名`);
    await page.getByRole('button', { name: '保存', exact: true }).click();
    const renamed = page.locator('div.group').filter({ has: page.getByText(`${tag}-改名`, { exact: true }) });
    await renamed.getByTitle('置顶').click();
    await expect(renamed.getByTitle('取消置顶')).toBeVisible();
    await question.fill('事务取消问题');
    await page.getByRole('button', { name: '发送', exact: true }).click();
    await expect.poll(async () => (await detail()).messages.at(-1).status).toBe('PROCESSING');
    await page.getByRole('button', { name: '停止生成', exact: true }).click();
    await expect(page.getByRole('alert')).toContainText('取消');
    await expect.poll(async () => (await detail()).messages.at(-1).status).toBe('CANCELLED');
    await renamed.getByTitle('删除', { exact: true }).click();
    await page.getByRole('button', { name: '确定删除', exact: true }).click();
    await expect(page.getByText(`${tag}-改名`, { exact: true })).toHaveCount(0);
    expect((await (await page.request.get(`/api/rag-chat/sessions/${sessionId}`)).json()).code).toBe(404);
  } finally {
    test.setTimeout(75_000);
    if (sessionId) await page.request.delete(`/api/rag-chat/sessions/${sessionId}`, { timeout: 5000 });
    if (kbId) await page.request.delete(`/api/knowledgebase/${kbId}`, { timeout: 5000 });
  }
});
