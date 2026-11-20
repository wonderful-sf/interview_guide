import { expect, test, type Page } from '@playwright/test';
import type { Conversation, ConversationListItem } from '../src/api/hireuCommunication';
import type { HireUJob } from '../src/api/hireuJobs';
import type { OnlineResume } from '../src/api/hireuResume';

const ok = (data: unknown) => ({ json: { code: 200, message: 'success', data } });

const job: HireUJob = {
  id: 1, title: 'Java 后端开发工程师', employmentType: 'FULL_TIME', city: '杭州',
  salaryNegotiable: true, salaryMin: null, salaryMax: null, experienceLevel: 'ONE_TO_THREE_YEARS',
  educationLevel: 'BACHELOR', skillTags: ['Java', 'Spring Boot'], description: '负责招聘平台服务开发。',
  hrNickname: '用户hrhr', status: 'PUBLISHED', createdAt: '2026-11-20T09:00:00', updatedAt: '2026-11-20T09:00:00',
};

const resume: OnlineResume = {
  id: 15, candidateAccountId: 12, nickname: '用户faj', avatarUrl: null, fullName: '小帆', gender: 'UNDISCLOSED', age: 26,
  jobIntentions: ['Java 后端开发'], skillTags: ['Java', 'Spring Boot'],
  workExperiences: [{ company: '甲公司', position: '后端工程师', startDate: '2023-07-01', endDate: null, current: true, description: '负责服务开发和维护。' }],
  projectExperiences: [{ name: '招聘平台', role: '后端开发', startDate: '2024-01-01', endDate: null, technologies: ['Java'], description: '实现岗位与消息服务。' }],
  educationExperiences: [{ school: '华南师范大学', major: '计算机', degree: '本科', startDate: '2019-09-01', endDate: '2023-06-30' }],
  isPublic: true, updatedAt: '2026-11-20T09:00:00',
};

async function mockSession(page: Page, role: 'HR' | 'CANDIDATE', username: string) {
  await page.route('**/api/auth/session', route => route.fulfill(ok({
    account: { id: role === 'HR' ? 5 : 12, username, nickname: `用户${username}`, role, avatarUrl: null },
    csrfToken: 'test-csrf', sharedWorkspaceEnabled: false,
  })));
}

function conversation(role: 'HR' | 'CANDIDATE', fields: Partial<Conversation> = {}): Conversation {
  return {
    id: 41, status: 'ACTIVE', counterpartId: role === 'HR' ? 12 : 5,
    counterpartRole: role === 'HR' ? 'CANDIDATE' : 'HR', counterpartNickname: role === 'HR' ? '用户faj' : '用户hrhr',
    counterpartAvatarUrl: null, contactStatus: 'LOCKED', contactRequestedBy: null,
    resumeStatus: 'LOCKED', resumeRequestedBy: null, sharedResumeFilename: null, actionsUnlocked: false, canSendMessage: false,
    actionMessage: null, job, counterpartResume: role === 'HR' ? resume : null,
    contacts: null,
    messages: [{ id: 1, senderAccountId: role === 'HR' ? 5 : 12, messageType: 'GREETING',
      content: role === 'HR' ? '你好，我看了你的在线简历，想和你聊聊这个岗位。' : '你好，我对这个岗位感兴趣，希望进一步沟通。',
      createdAt: '2026-11-20T09:00:00' }],
    ...fields,
  };
}

function listItem(role: 'HR' | 'CANDIDATE', fields: Partial<ConversationListItem> = {}): ConversationListItem {
  return {
    id: 41, status: 'ACTIVE', jobId: job.id, jobTitle: job.title,
    counterpartId: role === 'HR' ? 12 : 5, counterpartNickname: role === 'HR' ? '用户faj' : '用户hrhr',
    counterpartAvatarUrl: null, contactStatus: 'LOCKED', resumeStatus: 'LOCKED',
    lastMessage: '你好', updatedAt: '2026-11-20T09:00:00',
    canSendMessage: false, ...fields,
  };
}

test('窄屏返回消息列表后可以打开另一条会话', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockSession(page, 'CANDIDATE', 'faj');
  const names = ['第一位招聘者', '第二位招聘者'];
  await page.route('**/api/hireu/conversations**', route => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/hireu/conversations') {
      return route.fulfill(ok(names.map((name, index) => listItem('CANDIDATE', {
        id: 41 + index, counterpartNickname: name,
      }))));
    }
    const id = Number(path.split('/').at(-1));
    return route.fulfill(ok(conversation('CANDIDATE', { id, counterpartNickname: names[id - 41] })));
  });

  await page.goto('/messages');
  const first = page.getByRole('button', { name: /第一位招聘者/ });
  const second = page.getByRole('button', { name: /第二位招聘者/ });
  await expect(second).toBeVisible();
  await first.click();
  await expect(page).toHaveURL(/\/messages\/41$/);
  await page.getByRole('button', { name: '消息列表', exact: true }).click();
  await expect(page).toHaveURL(/\/messages$/);
  await expect(second).toBeVisible();
  await second.click();
  await expect(page).toHaveURL(/\/messages\/42$/);
  await expect(page.getByText('第二位招聘者', { exact: true }).last()).toBeVisible();
});

test('空列表自动显示新招呼，进入会话后只读取新增消息', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.clock.install();
  await mockSession(page, 'CANDIDATE', 'faj');
  let incoming = false;
  let details = conversation('CANDIDATE');
  const greeting = details.messages[0];
  const cursors: Array<string | null> = [];
  await page.route('**/api/hireu/conversations**', route => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/hireu/conversations') {
      return route.fulfill(ok(incoming ? [listItem('CANDIDATE')] : []));
    }
    const afterMessageId = url.searchParams.get('afterMessageId');
    cursors.push(afterMessageId);
    return route.fulfill(ok({
      ...details,
      messages: details.messages.filter(message => message.id > Number(afterMessageId)),
    }));
  });

  await page.goto('/messages');
  await expect(page.getByText('还没有沟通会话')).toBeVisible();
  incoming = true;
  await page.clock.fastForward(5000);
  await page.getByRole('button', { name: /用户hrhr/ }).click();
  const history = page.getByLabel('消息记录');
  await expect(history.getByText(greeting.content, { exact: true })).toBeVisible();
  expect(cursors).toEqual([null]);

  details = { ...details, canSendMessage: true, messages: [
    greeting, { ...greeting, id: 2, senderAccountId: 5, messageType: 'TEXT', content: '新增的一条回复' },
  ] };
  await page.clock.fastForward(5000);
  await expect(history.getByText('新增的一条回复', { exact: true })).toBeVisible();
  expect(cursors).toEqual([null, '1']);
  await page.clock.fastForward(5000);
  await expect.poll(() => cursors.at(-1)).toBe('2');
  await expect(history.getByText(greeting.content, { exact: true })).toHaveCount(1);
  await expect(history.getByText('新增的一条回复', { exact: true })).toHaveCount(1);
});

test('中文输入法选词不发送聊天草稿', async ({ page }) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  const active = conversation('CANDIDATE', { canSendMessage: true });
  const sent: string[] = [];
  await page.route('**/api/hireu/conversations**', route => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/hireu/conversations') return route.fulfill(ok([listItem('CANDIDATE')]));
    if (route.request().method() === 'POST') {
      sent.push(route.request().postDataJSON().content);
      return route.fulfill(ok({ ...active, canSendMessage: false }));
    }
    return route.fulfill(ok(active));
  });

  await page.goto('/messages/41');
  const input = page.getByRole('textbox', { name: '输入消息' });
  await input.fill('正在编辑的中文消息');
  const dispatched = await input.evaluate(el => el.dispatchEvent(new KeyboardEvent('keydown', {
    bubbles: true, cancelable: true, key: 'Enter', isComposing: true,
  })));
  expect(dispatched).toBe(true);
  await expect(input).toHaveValue('正在编辑的中文消息');
  expect(sent).toEqual([]);
  await input.press('Enter');
  await expect.poll(() => sent).toEqual(['正在编辑的中文消息']);
});

test('简历广场的长标签在五种视口保持在内容区内', async ({ page }) => {
  const longTag = 'SpringCloudMicroserviceArchitecturePlatformTesting';
  await mockSession(page, 'HR', 'hrhr');
  await page.route('**/api/hr/jobs', route => route.fulfill(ok([job])));
  await page.route('**/api/hr/resumes**', route => route.fulfill(ok([{
    ...resume, jobIntentions: [longTag], skillTags: [longTag], workExperiences: [],
  }])));
  await page.goto('/hr/resumes');
  const detail = page.getByRole('article');
  const tags = detail.getByRole('listitem').filter({ hasText: longTag });
  await expect(tags).toHaveCount(2);

  for (const width of [320, 390, 768, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await expect.poll(() => tags.evaluateAll(elements => {
      const article = elements[0].closest('article')!;
      const container = article.closest('main')!;
      const bounds = article.getBoundingClientRect();
      return container.scrollWidth <= container.clientWidth + 1 && elements.every(element => {
        const tag = element.getBoundingClientRect();
        return tag.left >= bounds.left && tag.right <= bounds.right;
      });
    }), { message: `检查 ${width} 视口的容器和标签宽度` }).toBe(true);
  }
});

test('求职者保存标签简历并可导出 PDF', async ({ page }, testInfo) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  let profile = {
    id: 12, username: 'faj', nickname: '用户faj', role: 'CANDIDATE', avatarUrl: null,
    phone: '', wechat: '', greetingMessage: '',
  };
  let saved: Record<string, unknown> | null = null;
  await page.route('**/api/profile', async route => {
    if (route.request().method() === 'GET') return route.fulfill(ok(profile));
    profile = { ...profile, ...route.request().postDataJSON() };
    return route.fulfill(ok(profile));
  });
  await page.route('**/api/candidate/resume/export', route => route.fulfill({
    status: 200, contentType: 'application/pdf', body: '%PDF-1.4\nHireU resume',
  }));
  await page.route('**/api/candidate/resume', async route => {
    if (route.request().method() === 'GET') return route.fulfill(ok({
      id: null, candidateAccountId: 12, nickname: '用户faj', avatarUrl: null, fullName: null, gender: null,
      age: null, jobIntentions: [], skillTags: [], workExperiences: [], projectExperiences: [],
      educationExperiences: [], isPublic: true, updatedAt: null,
    }));
    saved = route.request().postDataJSON();
    return route.fulfill(ok({ ...resume, ...saved, id: 15, candidateAccountId: 12, nickname: '用户faj' }));
  });

  await page.goto('/profile');
  await page.getByRole('button', { name: /在线简历/ }).click();
  const resumeDialog = page.getByRole('dialog', { name: '在线简历' });
  await expect(resumeDialog).toBeVisible();
  await expect(resumeDialog.locator('div.rounded-2xl')).toHaveCSS('opacity', '1');
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('aside').first()).toHaveCSS('width', '80px');
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await expect(resumeDialog.getByRole('button', { name: '保存在线简历' })).toBeInViewport();
  await page.screenshot({ path: testInfo.outputPath('online-resume-modal-mobile.png') });
  await expect(resumeDialog.getByLabel('在 HR 简历广场公开')).toBeChecked();
  await resumeDialog.getByLabel('姓名').fill('小帆');
  const intention = resumeDialog.getByLabel('求职意向');
  await intention.fill('Java 后端开发');
  await intention.press('Enter');
  const skills = resumeDialog.getByLabel('技能标签');
  await skills.fill('Java');
  await skills.press('Enter');
  await resumeDialog.getByRole('button', { name: '添加经历' }).click();
  await resumeDialog.getByLabel('公司').fill('甲公司');
  await resumeDialog.getByLabel('职位').fill('后端工程师');
  await resumeDialog.getByLabel('工作内容与成果').fill('负责服务开发和维护。');
  await resumeDialog.getByRole('button', { name: '保存在线简历' }).click();
  await expect(resumeDialog.getByRole('status')).toHaveText('在线简历已保存');
  expect(saved?.isPublic).toBe(true);
  expect(saved?.jobIntentions).toEqual(['Java 后端开发']);
  const downloadEvent = page.waitForEvent('download');
  await resumeDialog.getByRole('button', { name: '导出 PDF' }).click();
  const download = await downloadEvent;
  expect(download.suggestedFilename()).toBe('HireU在线简历.pdf');
});

test('从岗位发出招呼，收到首次回复后可连发消息，联系方式仍需确认', async ({ page }, testInfo) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  await page.route('**/api/jobs/tags', route => route.fulfill(ok([])));
  await page.route('**/api/jobs/1', route => route.fulfill(ok(job)));
  await page.route('**/api/jobs', route => route.fulfill(ok([job])));

  let allowReply = false;
  let active = conversation('CANDIDATE');
  let list = [listItem('CANDIDATE')];
  await page.route('**/api/hireu/conversations**', async route => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (url.pathname.endsWith('/from-job/1') && method === 'POST') return route.fulfill(ok(active));
    if (url.pathname === '/api/hireu/conversations' && method === 'GET') return route.fulfill(ok(list));
    if (url.pathname === '/api/hireu/conversations/41' && method === 'GET') {
      if (allowReply && active.messages.length === 1) {
        active = conversation('CANDIDATE', {
          actionsUnlocked: true, canSendMessage: true,
          contactStatus: 'AVAILABLE', resumeStatus: 'AVAILABLE',
          messages: [...active.messages, { id: 2, senderAccountId: 5, messageType: 'TEXT', content: '你好，可以介绍一下项目经历吗？', createdAt: '2026-11-20T09:01:00' }],
        });
      }
      return route.fulfill(ok(active));
    }
    if (url.pathname === '/api/hireu/conversations/41/messages' && method === 'POST') {
      const content = route.request().postDataJSON().content;
      active = { ...active, messages: [...active.messages, { id: active.messages.length + 1, senderAccountId: 12,
        messageType: 'TEXT', content, createdAt: '2026-11-20T09:02:00' }] };
      list = [listItem('CANDIDATE', { contactStatus: active.contactStatus, resumeStatus: active.resumeStatus,
        canSendMessage: true, lastMessage: content })];
      return route.fulfill(ok(active));
    }
    if (url.pathname === '/api/hireu/conversations/41/contacts/request' && method === 'POST') {
      active = conversation('CANDIDATE', {
        actionsUnlocked: true, canSendMessage: true, contactStatus: 'PENDING', contactRequestedBy: 12,
        resumeStatus: 'AVAILABLE', messages: [...active.messages, { id: active.messages.length + 1, senderAccountId: 12,
          messageType: 'CONTACT_REQUEST', content: '申请交换联系方式', createdAt: '2026-11-20T09:03:00' }],
      });
      list = [listItem('CANDIDATE', { contactStatus: 'PENDING', resumeStatus: 'AVAILABLE',
        canSendMessage: true, lastMessage: '申请交换联系方式' })];
      return route.fulfill(ok(active));
    }
    return route.continue();
  });

  await page.goto('/jobs/1');
  await page.getByRole('button', { name: '立即沟通' }).click();
  await expect(page).toHaveURL(/\/messages\/41$/);
  await expect(page.getByText('你好，我对这个岗位感兴趣，希望进一步沟通。')).toBeVisible();
  await expect(page.getByLabel('输入消息')).toBeDisabled();
  await expect(page.getByText('已读')).toHaveCount(0);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('aside').first()).toHaveCSS('width', '80px');
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  expect((await page.locator('main').first().boundingBox())?.width).toBeGreaterThanOrEqual(280);
  await page.screenshot({ path: testInfo.outputPath('messages-mobile.png') });
  allowReply = true;
  await expect(page.getByText('你好，可以介绍一下项目经历吗？')).toBeVisible({ timeout: 10_000 });
  const input = page.getByRole('textbox', { name: '输入消息' });
  const history = page.getByLabel('消息记录');
  for (const message of ['感谢回复', '我再补充一条项目经历']) {
    await expect(input).toBeEnabled();
    await input.fill(message);
    await page.getByRole('button', { name: '发送消息' }).click();
    await expect(history.getByText(message, { exact: true })).toBeVisible();
    await expect(input).toHaveValue('');
  }
  await expect(input).toBeEnabled();
  await page.getByRole('button', { name: '交换联系方式' }).click();
  await expect(page.getByText('等待对方确认联系方式')).toBeVisible();
  await expect(page.getByText('13800138000')).toHaveCount(0);
  await expect(page.getByText('已读')).toHaveCount(0);
});

test('HR 从简历广场选择岗位发起招呼并查看在线简历', async ({ page }, testInfo) => {
  await mockSession(page, 'HR', 'hrhr');
  await page.route('**/api/hr/resumes', route => route.fulfill(ok([resume])));
  await page.route('**/api/hr/jobs', route => route.fulfill(ok([job])));

  const initial = conversation('HR');
  let detailReads = 0;
  await page.route('**/api/hireu/conversations**', async route => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (url.pathname === '/api/hireu/conversations/from-resume/12' && method === 'POST') return route.fulfill(ok(initial));
    if (url.pathname === '/api/hireu/conversations' && method === 'GET') return route.fulfill(ok([listItem('HR')]));
    if (url.pathname === '/api/hireu/conversations/41' && method === 'GET') {
      detailReads++;
      const value = detailReads > 1 ? conversation('HR', {
        actionsUnlocked: true, canSendMessage: true, resumeStatus: 'AVAILABLE', contactStatus: 'AVAILABLE',
        messages: [...initial.messages, { id: 2, senderAccountId: 12, messageType: 'TEXT', content: '你好，可以聊聊项目吗？', createdAt: '2026-11-20T09:01:00' }],
      }) : initial;
      return route.fulfill(ok(value));
    }
    if (url.pathname === '/api/hireu/conversations/41/resume/request' && method === 'POST') {
      return route.fulfill(ok(conversation('HR', { actionsUnlocked: true, canSendMessage: true,
        resumeStatus: 'PENDING', resumeRequestedBy: 5, contactStatus: 'AVAILABLE' })));
    }
    return route.continue();
  });

  await page.goto('/hr/resumes');
  await expect(page.getByRole('heading', { name: '简历广场' })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('resume-plaza-desktop.png') });
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('aside').first()).toHaveCSS('width', '80px');
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  expect((await page.locator('main').first().boundingBox())?.width).toBeGreaterThanOrEqual(280);
  await page.screenshot({ path: testInfo.outputPath('resume-plaza-mobile.png'), fullPage: true });
  await page.getByRole('button', { name: '立即沟通' }).click();
  await expect(page.getByRole('dialog', { name: '选择沟通岗位' })).toBeVisible();
  await page.getByRole('button', { name: '发送招呼' }).click();
  await expect(page).toHaveURL(/\/messages\/41$/);
  await expect(page.getByText('你好，我看了你的在线简历，想和你聊聊这个岗位。')).toBeVisible();
  await page.getByRole('button', { name: '查看求职者在线简历' }).click();
  const resumeDialog = page.getByRole('dialog', { name: '求职者在线简历' });
  await expect(resumeDialog.getByText('华南师范大学')).toBeVisible();
  await expect(resumeDialog.getByText('13800138000')).toHaveCount(0);
  await page.keyboard.press('Escape');
  await page.waitForTimeout(5500);
  await expect(page.getByRole('button', { name: '申请简历' })).toBeVisible();
  await page.getByRole('button', { name: '申请简历' }).click();
  await expect(page.getByText('等待求职者确认简历申请')).toBeVisible();
});

test('确认不感兴趣后保留会话和历史消息', async ({ page }) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  let isClosed = false;
  const pending = conversation('CANDIDATE', {
    status: 'DECLINED_PENDING', canSendMessage: false,
    actionMessage: '对方表示暂时不感兴趣，请确认结束沟通。',
    messages: [{ id: 1, senderAccountId: 5, messageType: 'NOT_INTERESTED', content: '对方暂时不感兴趣，等待确认', createdAt: '2026-11-20T09:00:00' }],
  });
  const closed = conversation('CANDIDATE', {
    status: 'CLOSED', canSendMessage: false, actionMessage: '该沟通已结束。',
    messages: [...pending.messages, { id: 2, senderAccountId: 12, messageType: 'NOT_INTERESTED_CONFIRMED', content: '已确认结束沟通', createdAt: '2026-11-20T09:01:00' }],
  });
  await page.route('**/api/hireu/conversations**', async route => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (url.pathname === '/api/hireu/conversations' && method === 'GET') return route.fulfill(ok([
      isClosed
        ? listItem('CANDIDATE', { status: 'CLOSED', lastMessage: '已确认结束沟通' })
        : listItem('CANDIDATE', { status: 'DECLINED_PENDING', lastMessage: '对方暂时不感兴趣，等待确认' }),
    ]));
    if (url.pathname === '/api/hireu/conversations/41' && method === 'GET') return route.fulfill(ok(isClosed ? closed : pending));
    if (url.pathname === '/api/hireu/conversations/41/confirm-close' && method === 'POST') {
      isClosed = true;
      return route.fulfill(ok(closed));
    }
    return route.continue();
  });

  await page.goto('/messages/41');
  await expect(page.getByText('对方表示暂时不感兴趣，请确认结束沟通。')).toBeVisible();
  await page.getByRole('button', { name: '确认结束沟通' }).click();
  const conversationRow = page.locator('aside').getByRole('button').filter({ hasText: '用户hrhr' });
  await expect(conversationRow).toContainText('沟通已结束');
  await expect(conversationRow).toContainText('已确认结束沟通');
  await expect(page.getByText('该沟通已结束，消息仅供查看。')).toBeVisible();
  await expect(page.getByText('已确认结束沟通').last()).toBeVisible();
});

test('交换联系方式需要同意，简历请求需要选定本人上传的文件后确认', async ({ page }) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  await page.route('**/api/resumes/files', route => route.fulfill(ok([
    { id: 17, filename: '前端简历.pdf' },
    { id: 23, filename: '后端开发简历.docx' },
  ])));
  let responseCount = 0;
  let active = conversation('CANDIDATE', {
    actionsUnlocked: true,
    canSendMessage: true,
    contactStatus: 'PENDING',
    contactRequestedBy: 5,
    resumeStatus: 'PENDING',
    resumeRequestedBy: 5,
    messages: [
      { id: 1, senderAccountId: 5, messageType: 'GREETING', content: '你好，我看了你的在线简历。', createdAt: '2026-11-20T09:00:00' },
      { id: 2, senderAccountId: 12, messageType: 'TEXT', content: '你好，可以聊聊岗位吗？', createdAt: '2026-11-20T09:01:00' },
      { id: 3, senderAccountId: 5, messageType: 'CONTACT_REQUEST', content: '申请交换联系方式', createdAt: '2026-11-20T09:02:00' },
      { id: 4, senderAccountId: 5, messageType: 'RESUME_REQUEST', content: '申请接收简历文件', createdAt: '2026-11-20T09:03:00' },
    ],
  });
  await page.route('**/api/hireu/conversations**', async route => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (url.pathname === '/api/hireu/conversations' && method === 'GET') return route.fulfill(ok([listItem('CANDIDATE')]));
    if (url.pathname === '/api/hireu/conversations/41' && method === 'GET') return route.fulfill(ok(active));
    if (url.pathname === '/api/hireu/conversations/41/contacts/respond' && method === 'POST') {
      active = { ...active, contactStatus: 'SHARED', contactRequestedBy: null,
        contacts: { candidatePhone: '13800138000', candidateWechat: 'candidate_wechat', hrPhone: '13900000001', hrWechat: 'hr_wechat' },
        messages: [...active.messages, { id: 5, senderAccountId: 12, messageType: 'CONTACT_ACCEPTED', content: '已同意交换联系方式', createdAt: '2026-11-20T09:04:00' }] };
      return route.fulfill(ok(active));
    }
    if (url.pathname === '/api/hireu/conversations/41/resume/respond' && method === 'POST') {
      responseCount++;
      expect(route.request().postDataJSON()).toEqual({ accepted: true, resumeId: 23 });
      active = { ...active, resumeStatus: 'SHARED', resumeRequestedBy: null, sharedResumeFilename: '后端开发简历.docx',
        messages: [...active.messages, { id: 6, senderAccountId: 12, messageType: 'RESUME_ACCEPTED', content: '已发送简历文件 后端开发简历.docx', createdAt: '2026-11-20T09:05:00' }] };
      return route.fulfill(ok(active));
    }
    return route.continue();
  });

  await page.goto('/messages/41');
  await expect(page.getByText('申请交换联系方式')).toBeVisible();
  await expect(page.getByText('13800138000')).toHaveCount(0);
  await page.getByRole('button', { name: '同意交换' }).click();
  await expect(page.getByText('13900000001')).toBeVisible();
  await expect(page.getByText('hr_wechat')).toBeVisible();
  await page.getByRole('button', { name: '同意分享简历' }).click();
  const picker = page.getByRole('dialog', { name: '选择简历文件' });
  await expect(picker.getByRole('button', { name: '确认发送' })).toBeDisabled();
  await picker.getByRole('radio', { name: '前端简历.pdf' }).check();
  await picker.getByRole('button', { name: '取消' }).click();
  await expect(picker).toHaveCount(0);
  expect(responseCount).toBe(0);
  await page.getByRole('button', { name: '同意分享简历' }).click();
  await picker.getByRole('radio', { name: '后端开发简历.docx' }).check();
  for (const width of [320, 390, 768, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await expect(picker.getByRole('button', { name: '确认发送' })).toBeVisible();
    expect(await picker.evaluate(dialog => dialog.scrollWidth)).toBeLessThanOrEqual(width);
  }
  await picker.getByRole('button', { name: '确认发送' }).click();
  await expect(picker).toHaveCount(0);
  await expect(page.getByText('已发送简历文件 后端开发简历.docx')).toBeVisible();
  expect(responseCount).toBe(1);
});

test('没有文件时可以从聊天前往简历管理上传', async ({ page }) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  await page.route('**/api/hireu/conversations', route => route.fulfill(ok([listItem('CANDIDATE')])));
  await page.route('**/api/hireu/conversations/41', route => route.fulfill(ok(conversation('CANDIDATE', {
    actionsUnlocked: true, canSendMessage: true, contactStatus: 'AVAILABLE', resumeStatus: 'AVAILABLE',
  }))));
  await page.route('**/api/resumes/files', route => route.fulfill(ok([])));
  await page.goto('/messages/41');
  await page.getByRole('button', { name: '发送简历', exact: true }).click();
  const picker = page.getByRole('dialog', { name: '选择简历文件' });
  await expect(picker.getByRole('button', { name: '确认发送' })).toBeDisabled();
  await picker.getByRole('link', { name: '去上传简历' }).click();
  await expect(page).toHaveURL(/\/upload$/);
  await expect(page.locator('input[type="file"]')).toBeAttached();
});
