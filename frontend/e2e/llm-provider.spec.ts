import { test, expect } from '../test-support/real-candidate';

test('模型设置新增、密钥掩码、测试、编辑、双默认切换、刷新与删除', async ({ page }) => {
  const id = `test-browser-${Date.now()}`;
  const defaults = (await (await page.request.get('/api/llm-provider/default-provider')).json()).data;
  try {
    await page.goto('/settings');
    await expect(page.getByRole('heading', { name: '系统设置', exact: true })).toBeVisible();
    await expect(page.getByText('本版本暂未开放语音模块。')).toBeVisible();
    await page.getByRole('button', { name: '新增 Provider', exact: true }).click();
    let modal = page.getByRole('dialog', { name: '新增 Provider' });
    await modal.getByPlaceholder('例如: dashscope, deepseek, glm, kimi').fill(id);
    await modal.getByPlaceholder('例如: https://api.openai.com/v1').fill('http://127.0.0.1:18091/v1');
    await modal.getByPlaceholder('输入 API Key').fill('test-browser-secret');
    await modal.getByPlaceholder('例如: qwen3.5-flash, deepseek-v4-flash, glm-5').fill('test-chat');
    await modal.getByRole('checkbox', { name: '支持 Embedding' }).check();
    await modal.getByPlaceholder('例如: text-embedding-v3, embedding-3').fill('test-embedding');
    await modal.getByRole('button', { name: '保存', exact: true }).click();
    await expect(modal).toHaveCount(0);
    const card = page.locator('div').filter({ has: page.getByRole('heading', { name: id, exact: true }) })
      .filter({ has: page.getByTitle('测试连接') }).last();
    await expect(card).toContainText('********');
    await expect(card).not.toContainText('test-browser-secret');
    await card.getByTitle('测试连接').click();
    await expect(card).toContainText('聊天连接成功');
    await card.getByTitle('编辑', { exact: true }).click();
    modal = page.getByRole('dialog', { name: '编辑 Provider' });
    await expect(modal.getByPlaceholder('留空则保持原值')).toHaveValue('');
    await modal.getByPlaceholder('例如: qwen3.5-flash, deepseek-v4-flash, glm-5').fill('edited-chat');
    await modal.getByRole('button', { name: '保存', exact: true }).click();
    await expect(card).toContainText('edited-chat');
    await card.getByTitle('设为默认文字服务').click();
    await page.getByRole('button', { name: '确认设置', exact: true }).click();
    await expect(card.getByText('文字默认', { exact: true })).toBeVisible();
    await card.getByTitle('设为默认向量服务').click();
    await expect(page.getByText(/已有文档会变为未索引/)).toBeVisible();
    await page.getByRole('button', { name: '确认设置', exact: true }).click();
    await expect(card.getByText('向量默认', { exact: true })).toBeVisible();
    await page.reload();
    await expect(card.getByText('文字默认', { exact: true })).toBeVisible();
    await expect(card.getByText('向量默认', { exact: true })).toBeVisible();
    const stored = (await (await page.request.get(`/api/llm-provider/${id}`)).json()).data;
    expect(stored.maskedApiKey).toBe('********');
    expect(stored.model).toBe('edited-chat');
    await page.request.put('/api/llm-provider/default-provider', { data: defaults });
    await page.request.put('/api/llm-provider/default-embedding-provider', { data: defaults });
    await page.reload();
    await card.getByTitle('删除', { exact: true }).click();
    await page.getByRole('button', { name: '确定删除', exact: true }).click();
    await expect(page.getByRole('heading', { name: id, exact: true })).toHaveCount(0);
  } finally {
    await page.request.put('/api/llm-provider/default-provider', { data: defaults });
    await page.request.put('/api/llm-provider/default-embedding-provider', { data: defaults });
    await page.request.delete(`/api/llm-provider/${id}`);
  }
});
