import { test, expect } from '@playwright/test';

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
