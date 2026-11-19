import { randomUUID } from 'node:crypto';
import { test, expect } from '../test-support/real-candidate';

const api = '/api/interview-schedule';

for (const source of ['feishu', 'tencent'] as const) {
  test(`${source} AI 结果只填表，确认编辑保存后才创建日程（模拟解析）`, async ({ page, request }) => {
    const company = `邀约解析测试-${randomUUID().slice(0, 8)}`;
    const meetingLink = source === 'feishu' ? 'https://meeting.feishu.cn/test' : '会议号: 123456789 密码: 2468';
    // 解析使用固定 AI 响应，避免普通回归调用付费模型；保存和查询仍走真实后端。
    await page.route(`**${api}/parse`, route => {
      expect(Object.keys(route.request().postDataJSON())).toEqual(['rawText']);
      return route.fulfill({ json: {
        code: 200, message: 'success',
        data: { success: true, parseMethod: 'ai', log: 'AI 解析成功', data: {
          companyName: company, position: 'Java后端', interviewTime: '2041-06-01T14:00:00',
          interviewType: 'VIDEO', meetingLink, roundNumber: 2,
        } },
      } });
    });
    let createdId: number | undefined;
    try {
      await page.goto('/interview-schedule');
      await page.getByRole('button', { name: '添加面试', exact: true }).click();
      const meeting = source === 'feishu' ? 'https://meeting.feishu.cn/test' : '腾讯会议 会议号：123456789 密码：2468';
      await page.locator('textarea').fill(`公司：${company}\n岗位：Java后端\n时间：2041-06-01 14:00\n第二轮\n${meeting}`);
      const parsed = page.waitForResponse(response => response.url().endsWith(`${api}/parse`));
      await page.getByRole('button', { name: '解析文本', exact: true }).click();
      const result = await (await parsed).json();
      expect(result.code).toBe(200);
      expect(result.data.parseMethod).toBe('ai');
      await expect(page.getByText('解析成功', { exact: true })).toBeVisible();
      await expect(page.getByText(company, { exact: true })).toBeVisible();
      const before = await (await request.get(api)).json();
      expect(before.data.some((row: { companyName: string }) => row.companyName === company)).toBe(false);

      await page.getByRole('button', { name: '确认并编辑', exact: true }).click();
      const form = page.locator('form').filter({ has: page.locator('input[type="number"]') });
      await expect(form.locator('input[type="text"]').nth(0)).toHaveValue(company);
      await expect(form.locator('input[type="number"]')).toHaveValue('2');
      await form.locator('input[type="text"]').nth(1).fill('Java后端工程师');
      const saved = page.waitForResponse(response => response.url().endsWith(api) && response.request().method() === 'POST');
      await page.getByRole('button', { name: '保存', exact: true }).click();
      const savedResult = await (await saved).json();
      expect(savedResult.code).toBe(200);
      createdId = savedResult.data.id;
      expect(savedResult.data.position).toBe('Java后端工程师');
      expect(savedResult.data.roundNumber).toBe(2);
      expect(savedResult.data.meetingLink).toBe(meetingLink);
      const stored = await (await request.get(`${api}/${createdId}`)).json();
      expect(stored.data.companyName).toBe(company);
    } finally {
      // 即使保存响应之后断言失败，也只清理本用例创建的记录。
      if (createdId === undefined) {
        const list = await (await request.get(api)).json();
        createdId = list.data?.find((row: { companyName: string }) => row.companyName === company)?.id;
      }
      if (createdId !== undefined) {
        expect((await (await request.delete(`${api}/${createdId}`)).json()).code).toBe(200);
      }
    }
  });
}

test('解析失败时可以转到手动填写', async ({ page }) => {
  // 浏览器测试固定失败响应，避免为错误场景调用付费模型。
  await page.route(`**${api}/parse`, route => route.fulfill({ json: {
    code: 200, message: 'success',
    data: { success: false, data: null, parseMethod: 'none', log: '解析失败，请手动输入' },
  } }));
  await page.goto('/interview-schedule');
  await page.getByRole('button', { name: '添加面试', exact: true }).click();
  await page.locator('textarea').fill('缺少公司岗位和时间的信息');
  await page.getByRole('button', { name: '解析文本', exact: true }).click();
  await expect(page.getByText('解析失败', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '手动输入', exact: true }).click();
  const form = page.locator('form').filter({ has: page.locator('input[type="number"]') });
  await expect(form.locator('input[type="text"]').nth(0)).toBeVisible();
  await expect(form.locator('input[type="text"]').nth(0)).toHaveValue('');
});
