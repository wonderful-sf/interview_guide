import { test, expect } from '@playwright/test';

test('unfinished interview only returns null for an explicit no-session result', async ({ page }) => {
  await page.route('**/api/interview/sessions/unfinished/*', route => {
    const id = new URL(route.request().url()).pathname.split('/').pop();
    if (id === '4') return route.abort('internetdisconnected');
    const status = id === '2' ? 401 : id === '3' ? 500 : 200;
    const code = id === '1' ? 3001 : status;
    return route.fulfill({ status, json: { code, message: String(code), data: null } });
  });
  await page.goto('/');
  const outcomes = await page.evaluate(async () => {
    const { interviewApi } = await import('/src/api/interview.ts');
    return Promise.all([1, 2, 3, 4].map(async id => {
      try {
        return await interviewApi.findUnfinishedSession(id);
      } catch (error) {
        return error instanceof Error ? error.message : String(error);
      }
    }));
  });
  expect(outcomes).toEqual([null, '401', '500', '网络连接失败，请检查网络']);
});

test('list failures are visible and retry restores the empty state', async ({ page }) => {
  await page.route('**/api/auth/session', route => route.fulfill({ json: {
    code: 200, message: 'success', data: {
      account: { id: 1, username: 'candidate', nickname: '求职者', role: 'CANDIDATE', avatarUrl: null },
      csrfToken: 'test-csrf', sharedWorkspaceEnabled: true,
    },
  } }));
  let failed = true;
  await page.route(url => ['/api/resumes', '/api/knowledgebase/list', '/api/rag-chat/sessions'].includes(url.pathname), route =>
    route.fulfill({ json: failed
      ? { code: 500, message: '系统繁忙，请稍后重试', data: null }
      : { code: 200, message: 'success', data: [] } }));

  await page.goto('/history');
  const resumeError = page.getByRole('alert').filter({ hasText: '加载简历记录失败' });
  await expect(resumeError).toBeVisible();
  await expect(page.getByText('暂无简历记录')).toHaveCount(0);
  failed = false;
  await resumeError.getByRole('button', { name: '重试' }).click();
  await expect(page.getByText('暂无简历记录')).toBeVisible();

  failed = true;
  await page.goto('/knowledgebase/chat');
  const knowledgeError = page.getByRole('alert').filter({ hasText: '加载知识库失败' });
  const historyError = page.getByRole('alert').filter({ hasText: '加载对话历史失败' });
  await expect(knowledgeError).toBeVisible();
  await expect(historyError).toBeVisible();
  await expect(page.getByText('暂无对话历史')).toHaveCount(0);
  failed = false;
  await knowledgeError.getByRole('button', { name: '重试' }).click();
  await historyError.getByRole('button', { name: '重试' }).click();
  await expect(page.getByText('暂无对话历史')).toBeVisible();
  await expect(knowledgeError).toHaveCount(0);
});

// 浏览器运行实际API与SSE解析器；本地Response逐段喂入，覆盖网络任意切帧。
test('RAG stream waits for complete events, preserves Markdown and reports errors', async ({ page }) => {
  await page.goto('/');
  const result = await page.evaluate(async () => {
    const { knowledgeBaseApi } = await import('/src/api/knowledgebase.ts');
    const original = window.fetch;
    const chunks: string[] = []; const errors: string[] = []; let completed = 0;
    const encoder = new TextEncoder();
    let push!: ReadableStreamDefaultController<Uint8Array>;
    const body = new ReadableStream<Uint8Array>({ start(controller) { push = controller; } });
    window.fetch = async () => new Response(body, { headers: { 'Content-Type': 'text/event-stream' } });
    try {
      const request = knowledgeBaseApi.queryKnowledgeBaseStream({ knowledgeBaseIds: [1], question: '事务' },
        text => chunks.push(text), () => completed++, error => errors.push(error.message));
      push.enqueue(encoder.encode('data:第一段\\n第二段\n'));
      await new Promise(resolve => setTimeout(resolve, 30));
      const beforeBoundary = [...chunks];
      push.enqueue(encoder.encode('\ndata:  保留缩进\n\nevent:error\ndata:{"code":6004,"message":"模拟生成失败"}\n\n'));
      push.close(); await request;
      return { chunks, beforeBoundary, completed, errors };
    } finally { window.fetch = original; }
  });
  expect(result.beforeBoundary).toEqual([]);
  expect(result.chunks).toEqual(['第一段\n第二段', ' 保留缩进']);
  expect(result.completed).toBe(0);
  expect(result.errors).toEqual(['模拟生成失败']);
});

test('RAG stream completes normally after split UTF8 and multiline data', async ({ page }) => {
  await page.goto('/');
  const result = await page.evaluate(async () => {
    const { streamSse } = await import('/src/api/stream.ts');
    const original = window.fetch; const chunks: string[] = []; let completed = 0;
    const bytes = new TextEncoder().encode('data:中文\r\ndata:第二行\r\n\r\n');
    window.fetch = async () => new Response(new ReadableStream({ start(controller) {
      for (const byte of bytes) controller.enqueue(Uint8Array.of(byte)); controller.close();
    } }), { headers: { 'Content-Type': 'text/event-stream' } });
    try {
      await streamSse({ url: '/test', init: {}, onMessage: text => chunks.push(text),
        onComplete: () => completed++, onError: error => { throw error; }, parseMode: 'event' });
      return { chunks, completed };
    } finally { window.fetch = original; }
  });
  expect(result).toEqual({ chunks: ['中文\n第二行'], completed: 1 });
});
