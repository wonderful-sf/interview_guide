import { test, expect } from '../test-support/real-candidate';

test('严格容量、抽题、刷新恢复、全部答题、评估回跳、知识库历史和PDF', async ({ page }) => {
  const tag = `kb-interview-browser-${Date.now()}`;
  let kbId: number | undefined;
  let sessionId: string | undefined;
  await page.route('**/api/voice-interview/**', route => route.fulfill({ json: { code: 200, data: [], message: '成功' } }));
  try {
    const upload = await (await page.request.post('/api/knowledgebase/upload', {
      multipart: { file: { name: `${tag}.txt`, mimeType: 'text/plain', buffer: Buffer.from(`题库面试笔记。${tag}`) }, name: tag },
    })).json();
    expect(upload.code).toBe(200);
    kbId = upload.data.knowledgeBase.id;
    await expect.poll(async () => (await (await page.request.get(`/api/knowledgebase/${kbId}`)).json()).data.vectorStatus,
      { timeout: 20_000 }).toBe('COMPLETED');
    for (let i = 0; i < 5; i++) {
      const question = await (await page.request.post(`/api/knowledgebase/${kbId}/questions`, {
        data: { category: i < 4 ? 'Redis' : 'JVM', difficulty: 'mid', question: `面试主问题${i}`,
          referenceAnswer: `题库标准答案${i}`, keyPoints: ['题库评分点'], scoringRubric: '命中要点得分', status: 'ACTIVE',
          followUps: i < 4 ? [{ question: `面试追问题${i}`, referenceAnswer: `追问标准答案${i}`, keyPoints: ['追问评分点'], scoringRubric: '追问规则' }] : [] },
      })).json();
      expect(question.code).toBe(200);
    }
    await page.goto('/knowledgebase-interview');
    await expect(page.getByRole('heading', { name: '知识库面试', exact: true })).toBeVisible();
    await expect(page.getByRole('heading', { name: tag, exact: true })).toBeVisible();
    await page.getByRole('button', { name: '开始面试', exact: true }).click();
    const modal = page.getByRole('dialog', { name: '开始知识库面试' });
    await expect(modal).toBeVisible();
    await expect(modal.getByText('正在统计可用题目…')).toHaveCount(0);
    await expect(modal.getByRole('button', { name: '开始面试', exact: true })).toBeDisabled();
    await modal.getByRole('combobox', { name: '主问题数', exact: true }).selectOption('3');
    await expect(modal.getByRole('button', { name: '开始面试', exact: true })).toBeEnabled();
    await modal.getByRole('combobox', { name: '面试方向', exact: true }).selectOption('JVM');
    await expect(modal.getByText('正在统计可用题目…')).toHaveCount(0);
    await expect(modal.getByRole('button', { name: '开始面试', exact: true })).toBeDisabled();
    await modal.getByRole('combobox', { name: '面试方向', exact: true }).selectOption('Redis');
    await expect(modal.getByRole('button', { name: '开始面试', exact: true })).toBeEnabled();
    await expect(modal.getByRole('combobox', { name: '每题追问', exact: true }).locator('option[value="2"]')).toHaveAttribute('disabled', '');
    const created = page.waitForResponse(r => r.url().endsWith('/api/knowledgebase-interviews/sessions') && r.request().method() === 'POST');
    await modal.getByRole('button', { name: '开始面试', exact: true }).click();
    const session = (await (await created).json()).data;
    sessionId = session.sessionId;
    expect(session.totalQuestions).toBe(6);
    expect(session.knowledgeBaseId).toBe(kbId);
    await expect(page).toHaveURL(new RegExp(`/knowledgebase-interview/${sessionId}$`));
    await expect(page.getByRole('textbox')).toBeVisible();
    await page.request.put(`/api/interview/sessions/${sessionId}/answers`, { data: { questionIndex: 0, answer: '知识库面试草稿' } });
    await page.reload();
    await expect(page.getByRole('textbox')).toHaveValue('知识库面试草稿');
    for (let i = 0; i < 6; i++) {
      await expect(page.getByText(`题目 ${i + 1} / 6`, { exact: true })).toBeVisible();
      await page.getByRole('textbox').fill(`第${i + 1}题：按题库的机制和边界回答。`);
      await page.getByRole('button', { name: '提交', exact: true }).click();
    }
    await expect(page).toHaveURL(new RegExp(`/knowledgebase-interview/${kbId}/interviews/${sessionId}$`), { timeout: 20_000 });
    const detail = (await (await page.request.get(`/api/interview/sessions/${sessionId}/details`)).json()).data;
    expect(detail.sourceType).toBe('KNOWLEDGE_BASE');
    expect(detail.knowledgeBaseId).toBe(kbId);
    expect(detail.answers).toHaveLength(6);
    expect(detail.referenceAnswers[0].referenceAnswer).toMatch(/^题库标准答案/);
    await page.goto(`/knowledgebase-interview/${kbId}/interviews`);
    const row = page.getByRole('row').filter({ hasText: sessionId!.slice(-8) });
    await expect(row).toContainText('Redis');
    const download = page.waitForEvent('download');
    await row.getByTitle('导出PDF').click();
    expect((await download).suggestedFilename()).toMatch(/\.pdf$/);
    await row.getByTitle('删除', { exact: true }).click();
    await page.getByRole('button', { name: '确定删除', exact: true }).click();
    await expect(row).toHaveCount(0);
  } finally {
    if (sessionId) await page.request.delete(`/api/interview/sessions/${sessionId}`);
    if (kbId) await page.request.delete(`/api/knowledgebase/${kbId}`);
  }
});
