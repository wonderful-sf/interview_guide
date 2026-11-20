import type { Page } from '@playwright/test';
import { adminTest as test, expect, loginTestAccount } from '../test-support/real-candidate';

const baseUrl = 'http://127.0.0.1:18091/v1';
const viewportWidths = [320, 390, 768, 1024, 1440];

async function checkLayout(page: Page, anchor: string) {
  for (const width of viewportWidths) {
    await page.setViewportSize({ width, height: 900 });
    await expect(page.getByRole('heading', { name: anchor, exact: true })).toBeVisible();
    await expect.poll(() => page.evaluate(() => {
      const main = document.querySelector('main');
      return document.documentElement.scrollWidth <= innerWidth
        && (!main || main.scrollWidth <= main.clientWidth + 1);
    })).toBe(true);
  }
}

test('管理员通过侧栏配置独立的文字模型和全局向量模型', async ({ page }) => {
  const id = 'test-browser-' + Date.now();
  const vectorPath = '/api/llm-provider/embedding/config';
  const defaultPath = '/api/llm-provider/default-provider';
  const previousDefault = (await (await page.request.get(defaultPath)).json()).data;
  const previousEmbedding = (await (await page.request.get(vectorPath)).json()).data;
  try {
    await page.goto('/admin');
    await page.getByRole('link', { name: '模型供应商' }).click();
    await expect(page).toHaveURL(/\/admin\/models$/);
    await checkLayout(page, '模型供应商');
    await page.getByRole('button', { name: '添加文字模型' }).click();
    const add = page.getByRole('dialog', { name: '添加文字模型' });
    await add.getByLabel('供应商编号').fill(id);
    await add.getByLabel('Base URL').fill(baseUrl);
    await add.getByLabel('模型名称').fill('browser-chat');
    await add.getByLabel('API Key').fill('test-browser-secret');
    await expect(add.getByText('向量模型')).toHaveCount(0);
    await page.setViewportSize({ width: 320, height: 700 });
    await expect(add.getByRole('button', { name: '保存', exact: true })).toBeEnabled();
    await add.getByRole('button', { name: '保存', exact: true }).click();

    const model = page.getByRole('article').filter({ has: page.getByRole('heading', { name: id, exact: true }) });
    await expect(model).toContainText('********');
    await expect(model).not.toContainText('test-browser-secret');
    await model.getByRole('button', { name: '测试连接' }).click();
    await expect(page.getByRole('status')).toContainText('文字模型连接成功');
    await model.getByRole('button', { name: '编辑', exact: true }).click();
    const edit = page.getByRole('dialog', { name: '编辑文字模型' });
    await expect(edit.getByLabel('API Key')).toHaveValue('');
    await edit.getByLabel('模型名称').fill('browser-chat-edited');
    await edit.getByRole('button', { name: '保存', exact: true }).click();
    await expect(model).toContainText('browser-chat-edited');
    await model.getByRole('button', { name: '设为默认' }).click();
    await page.getByRole('button', { name: '确认更换' }).click();
    await expect(model.getByText('平台默认')).toBeVisible();

    await page.getByRole('button', { name: '编辑向量模型' }).click();
    const vector = page.getByRole('dialog', { name: '编辑向量模型' });
    await expect(vector.getByLabel('供应商编号')).toHaveCount(0);
    await vector.getByLabel('模型名称').fill('browser-vector');
    await vector.getByRole('button', { name: '保存并重建向量' }).click();
    await page.getByRole('button', { name: '测试向量连接' }).click();
    await expect(page.getByRole('status')).toContainText('向量模型连接成功');
    await page.reload();
    await expect(model.getByText('平台默认')).toBeVisible();
    await expect(page.getByText('browser-vector', { exact: true })).toBeVisible();
    await page.request.put(defaultPath, { data: previousDefault });
    await page.reload();
    await model.getByRole('button', { name: '删除' }).click();
    await page.getByRole('button', { name: '确认删除' }).click();
    await expect(model).toHaveCount(0);
  } finally {
    await page.request.put(defaultPath, { data: previousDefault });
    await page.request.delete('/api/llm-provider/' + id);
    await page.request.put(vectorPath, { data: { baseUrl: previousEmbedding.baseUrl, model: previousEmbedding.model } });
  }
});

test('管理员上传文档，HR 和求职者从侧栏检索、阅读并独立问答', async ({ page, browser, baseURL, adminApi }) => {
  const tag = 'platform-doc-' + Date.now();
  const document = '事务保证数据一致性，异常时可以回滚，提交后保留修改。'.repeat(6) + tag;
  const sessions: Array<{ page: Page; id: number }> = [];
  let documentId: number | undefined;

  try {
    await page.goto('/admin');
    await page.getByRole('link', { name: '知识库管理' }).click();
    await page.getByRole('button', { name: '上传知识库' }).click();
    await page.locator('input[type=file]').setInputFiles({ name: tag + '.txt', mimeType: 'text/plain', buffer: Buffer.from(document) });
    await page.getByLabel(tag + '.txt的名称').fill(tag);
    const uploaded = page.waitForResponse(response => response.url().endsWith('/api/knowledgebase/upload'));
    await page.getByRole('button', { name: '加入上传队列 1 个文件' }).click();
    const result = await (await uploaded).json();
    expect(result.code, result.message).toBe(200);
    expect(result.data.duplicate).toBe(false);
    documentId = result.data.knowledgeBase.id;
    await expect(page.getByText('已完成', { exact: true })).toBeVisible({ timeout: 20_000 });

    for (const role of ['HR', 'CANDIDATE'] as const) {
      const username = 'test_' + role.toLowerCase() + '_' + Date.now();
      const login = await loginTestAccount(baseURL!, { role, username, password: 'isolated-browser-test' }, true);
      const context = await browser.newContext({ baseURL, storageState: login.storage, extraHTTPHeaders: { 'X-CSRF-TOKEN': login.csrf } });
      const user = await context.newPage();
      let chatId: number | undefined;

      try {
        await user.goto(role === 'HR' ? '/hr' : '/jobs');
        await expect(user.getByRole('link', { name: '模型供应商' })).toHaveCount(0);
        await user.goto('/admin/models');
        await expect(user).toHaveURL(role === 'HR' ? /\/hr$/ : /\/history$/);
        await user.getByRole('link', { name: '全局知识库' }).click();
        await checkLayout(user, '全局知识库');
        await user.getByRole('textbox', { name: '搜索知识库' }).fill(tag);
        const card = user.getByRole('article').filter({ hasText: tag });
        await expect(card).toHaveCount(1);
        await expect(user.getByRole('button', { name: '上传知识库' })).toHaveCount(0);
        await expect(card.getByRole('button', { name: '编辑分类' })).toHaveCount(0);
        await expect(card.getByRole('button', { name: '删除' })).toHaveCount(0);
        await card.getByRole('button', { name: '阅读', exact: true }).click();
        await expect(user.getByRole('dialog', { name: tag })).toContainText(document);
        await user.getByRole('button', { name: '关闭', exact: true }).click();

        await user.getByRole('link', { name: '问答助手' }).click();
        await expect(user.getByText(tag + ' 问答', { exact: true })).toHaveCount(0);
        await user.locator('div.cursor-pointer').filter({ has: user.getByText(tag, { exact: true }) }).getByRole('checkbox').check();
        await checkLayout(user, '问答助手');
        await user.setViewportSize({ width: 390, height: 844 });
        await user.getByPlaceholder('输入您的问题...').fill('事务有什么作用？');
        const created = user.waitForResponse(response => response.url().endsWith('/api/rag-chat/sessions')
          && response.request().method() === 'POST');
        await user.getByRole('button', { name: '发送', exact: true }).click();
        chatId = (await (await created).json()).data.id;
        await expect(user.getByText(/事务保证数据一致性/).last()).toBeVisible({ timeout: 15_000 });
        await expect.poll(async () => {
          const detail = await (await user.request.get('/api/rag-chat/sessions/' + chatId)).json();
          return detail.data?.messages?.at(-1)?.status;
        }).toBe('COMPLETED');
        sessions.push({ page: user, id: chatId! });
      } catch (error) {
        if (chatId) await user.request.delete('/api/rag-chat/sessions/' + chatId);
        await context.close();
        throw error;
      }
    }
    const [{ id: hrSession }, { page: candidate }] = sessions;
    const other = await (await candidate.request.get('/api/rag-chat/sessions/' + hrSession)).json();
    expect(other.code).toBe(404);
  } finally {
    for (const session of sessions) {
      await session.page.request.delete('/api/rag-chat/sessions/' + session.id);
      await session.page.context().close();
    }
    if (documentId) {
      const removed = await (await adminApi.delete('/api/knowledgebase/' + documentId)).json();
      expect(removed.code, removed.message).toBe(200);
    }
  }
});
