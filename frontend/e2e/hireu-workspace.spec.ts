import { expect, test, type Page } from '@playwright/test';
import type { HireUJob } from '../src/api/hireuJobs';
import type { KnowledgeBaseItem } from '../src/api/knowledgebase';

const ok = (data: unknown) => ({ json: { code: 200, message: 'success', data } });

const sampleJobs: HireUJob[] = [
  { id: 1, title: 'Java 后端开发工程师', employmentType: 'FULL_TIME', city: '杭州',
    salaryNegotiable: false, salaryMin: 15000, salaryMax: 25000, experienceLevel: 'ONE_TO_THREE_YEARS',
    educationLevel: 'BACHELOR', skillTags: ['Java', 'Spring Boot', 'PostgreSQL'],
    description: '负责招聘平台后端服务设计、开发与维护。',
    hrNickname: '用户hrhr', status: 'PUBLISHED', createdAt: '2026-11-19T10:00:00', updatedAt: '2026-11-19T10:00:00' },
  { id: 2, title: '产品经理', employmentType: 'FULL_TIME', city: '深圳',
    salaryNegotiable: false, salaryMin: 20000, salaryMax: 30000, experienceLevel: 'THREE_TO_FIVE_YEARS',
    educationLevel: 'BACHELOR', skillTags: ['产品规划', '需求分析'], description: '负责产品规划和需求分析。',
    hrNickname: '用户hrhr', status: 'PUBLISHED', createdAt: '2026-11-18T10:00:00', updatedAt: '2026-11-18T10:00:00' },
];

async function mockSession(page: Page, role: 'HR' | 'CANDIDATE' | 'ADMIN', username: string) {
  await page.route('**/api/auth/session', route => route.fulfill(ok({
    account: { id: role === 'ADMIN' ? 1 : role === 'HR' ? 2 : 3, username, nickname: `用户${username}`, role, avatarUrl: null },
    csrfToken: 'test-csrf', sharedWorkspaceEnabled: false,
  })));
}

test('求职者可按技术标签筛选并在岗位卡片和详情中查看标签', async ({ page }) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  let jobRequests = 0;
  await page.route('**/api/jobs**', async route => {
    const url = new URL(route.request().url());
    if (url.pathname === '/api/jobs/tags') return route.fulfill(ok(['Java', 'Spring Boot', 'PostgreSQL', '产品规划']));
    if (url.pathname === '/api/jobs/1') return route.fulfill(ok(sampleJobs[0]));
    if (url.pathname === '/api/jobs/2') return route.fulfill(ok(sampleJobs[1]));
    if (url.pathname === '/api/jobs') {
      jobRequests++;
      const query = url.searchParams.get('q')?.toLowerCase() ?? '';
      const tag = url.searchParams.get('tag') ?? '';
      const results = sampleJobs.filter(job => (!tag || job.skillTags.includes(tag))
        && (!query || `${job.title} ${job.description} ${job.skillTags.join(' ')}`.toLowerCase().includes(query)));
      return route.fulfill(ok(results));
    }
    return route.continue();
  });

  await page.goto('/jobs');
  await expect(page.getByRole('heading', { name: '招聘广场' })).toBeVisible();
  await expect(page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name: '个人中心' })).toBeVisible();
  await page.getByRole('button', { name: '打开账号菜单' }).click();
  const accountMenu = page.getByRole('link', { name: '个人资料' });
  await expect(accountMenu).toBeVisible();
  await expect(page.getByText('API Key', { exact: true })).toHaveCount(0);
  await page.keyboard.press('Escape');
  await page.getByLabel('搜索岗位').fill('Java');
  await expect(page).toHaveURL(/q=Java/);
  await page.getByRole('combobox', { name: '技术标签' }).selectOption('Java');
  await expect(page).toHaveURL(/tag=Java/);
  await page.getByRole('button', { name: '多卡片' }).click();
  const plazaJobCard = page.getByRole('button', { name: /Java 后端开发工程师/ });
  await expect(plazaJobCard).toBeVisible();
  await expect(plazaJobCard).toHaveCSS('border-radius', '12px');
  await expect(plazaJobCard.getByText('Spring Boot')).toBeVisible();
  await plazaJobCard.click();
  await expect(page).toHaveURL(/\/jobs\/1\?/);
  await expect(page.getByRole('heading', { name: 'Java 后端开发工程师' })).toBeVisible();
  await expect(page.getByText('¥15,000-¥25,000/月')).toBeVisible();
  await expect(page.getByRole('heading', { name: '技术标签' })).toBeVisible();
  await expect(page.getByText('PostgreSQL', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '返回招聘广场' }).click();
  await expect(page).toHaveURL(/\/jobs\?/);
  await expect(page.getByLabel('搜索岗位')).toHaveValue('Java');
  await expect(page.getByRole('combobox', { name: '技术标签' })).toHaveValue('Java');

  await page.getByRole('button', { name: '列表加详情' }).click();
  await page.getByRole('button', { name: /Java 后端开发工程师/ }).click();
  await expect(page.locator('article').getByRole('heading', { name: 'Java 后端开发工程师' })).toBeVisible();
  await expect(page).toHaveURL(/\/jobs\?/);
  await page.getByRole('button', { name: '收起侧边栏' }).click();
  await expect(page.getByRole('button', { name: '展开侧边栏' })).toBeVisible();
  await expect(page.locator('aside')).toHaveCSS('width', '80px');
  await expect(page.locator('main')).toHaveCSS('margin-left', '80px');
  const topBar = page.locator('main > header');
  await expect(topBar).toHaveCSS('position', 'fixed');
  await expect(topBar).toHaveCSS('top', '0px');
  await expect(topBar).toHaveCSS('left', '80px');
  await expect(page.locator('main')).toHaveCSS('padding-top', '56px');
  await expect(page.evaluate(() => localStorage.getItem('hireu.sidebar-collapsed'))).resolves.toBe('true');
  await page.getByRole('button', { name: '展开侧边栏' }).click();
  await expect(page.evaluate(() => localStorage.getItem('hireu.sidebar-collapsed'))).resolves.toBe('false');
});

test('HR 可通过弹窗维护岗位，卡片展示状态且删除前确认', async ({ page }) => {
  await mockSession(page, 'HR', 'hrhr');
  const ownJobs: HireUJob[] = [];
  await page.route('**/api/hr/jobs**', async route => {
    const method = route.request().method();
    const url = new URL(route.request().url());
    if (method === 'GET') return route.fulfill(ok(ownJobs));
    if (method === 'POST') {
      const input = route.request().postDataJSON();
      const job: HireUJob = { id: ownJobs.length + 10, ...input, hrNickname: '用户hrhr', status: 'PUBLISHED',
        createdAt: '2026-11-19T10:00:00', updatedAt: '2026-11-19T10:00:00' };
      ownJobs.unshift(job);
      return route.fulfill(ok(job));
    }
    const pathParts = url.pathname.split('/');
    const id = Number(pathParts.at(-1) === 'status' ? pathParts.at(-2) : pathParts.at(-1));
    const job = ownJobs.find(item => item.id === id);
    if (method === 'PUT' && job) {
      Object.assign(job, route.request().postDataJSON());
      return route.fulfill(ok(job));
    }
    if (method === 'PATCH' && job) {
      job.status = url.searchParams.get('status') as HireUJob['status'];
      return route.fulfill(ok(job));
    }
    if (method === 'DELETE' && job) {
      ownJobs.splice(ownJobs.indexOf(job), 1);
      return route.fulfill(ok(null));
    }
    return route.fulfill({ status: 404, json: { code: 404, message: '岗位不存在', data: null } });
  });
  await page.route('**/api/hr/resumes', route => route.fulfill(ok([])));

  await page.goto('/hr');
  const navigation = page.getByRole('navigation', { name: '主导航' });
  await expect(navigation.getByRole('link', { name: '全局知识库' })).toBeVisible();
  await expect(navigation.getByRole('link', { name: '问答助手' })).toBeVisible();
  await expect(navigation.getByRole('link', { name: '模型供应商' })).toHaveCount(0);
  const jobsLink = navigation.getByRole('link', { name: '岗位管理' });
  const resumesLink = navigation.getByRole('link', { name: '简历广场' });
  await expect(jobsLink).toBeVisible();
  await expect(jobsLink).toHaveClass(/bg-primary-50/);
  await expect(resumesLink).not.toHaveClass(/\bbg-primary-50\b/);
  await expect(navigation.getByRole('link', { name: '个人中心' })).toBeVisible();
  await resumesLink.click();
  await expect(page).toHaveURL(/\/hr\/resumes$/);
  await expect(resumesLink).toHaveClass(/bg-primary-50/);
  await expect(jobsLink).not.toHaveClass(/\bbg-primary-50\b/);
  await jobsLink.click();
  await expect(page).toHaveURL(/\/hr$/);
  await expect(jobsLink).toHaveClass(/bg-primary-50/);

  await page.getByRole('button', { name: '发布岗位' }).click();
  const publishModal = page.getByRole('dialog', { name: '发布岗位' });
  await expect(publishModal).toBeVisible();
  await expect(publishModal.locator(':scope > div > div')).toHaveCSS('border-radius', '16px');
  await publishModal.getByLabel('岗位名称').fill('Java 后端开发工程师');
  await publishModal.getByLabel('用工类型').selectOption('FULL_TIME');
  await publishModal.getByLabel('工作城市').fill('杭州');
  await publishModal.getByLabel('薪资面议').check();
  await expect(publishModal.getByLabel('月薪下限')).toHaveCount(0);
  await publishModal.getByLabel('薪资面议').uncheck();
  await publishModal.getByLabel('月薪下限').fill('15000');
  await publishModal.getByLabel('月薪上限').fill('25000');
  await publishModal.getByLabel('经验要求').selectOption('ONE_TO_THREE_YEARS');
  await publishModal.getByLabel('学历要求').selectOption('BACHELOR');
  const tagsInput = publishModal.getByRole('textbox', { name: '技术标签' });
  await tagsInput.fill('Java');
  await tagsInput.press('Enter');
  await tagsInput.fill('Spring Boot');
  await tagsInput.press('Enter');
  await tagsInput.fill('PostgreSQL');
  await tagsInput.press('Enter');
  await publishModal.getByLabel('岗位描述').fill('负责服务端开发。');
  await publishModal.getByRole('button', { name: '发布岗位' }).click();
  await expect(page.getByRole('heading', { name: 'Java 后端开发工程师' })).toBeVisible();
  const jobCard = page.locator('article').filter({ hasText: 'Java 后端开发工程师' }).first();
  await expect(jobCard).toHaveCSS('border-radius', '12px');
  await expect(jobCard.getByText('Spring Boot')).toBeVisible();
  await expect(jobCard.getByText('¥15,000-¥25,000/月')).toBeVisible();
  await expect(jobCard.getByText('招聘中', { exact: true })).toBeVisible();
  await jobCard.getByRole('button', { name: '编辑' }).click();
  const editModal = page.getByRole('dialog', { name: '编辑岗位' });
  await expect(editModal).toBeVisible();
  await editModal.getByLabel('岗位名称').fill('Java 后端开发工程师（资深）');
  await expect(editModal.getByLabel('月薪下限')).toHaveValue('15000');
  await expect(editModal.getByText('PostgreSQL')).toBeVisible();
  await editModal.getByRole('button', { name: '保存修改' }).click();
  await expect(page.getByRole('heading', { name: 'Java 后端开发工程师（资深）' })).toBeVisible();
  await expect(page.getByRole('status')).toHaveCount(0);
  const updatedJobCard = page.locator('article').filter({ hasText: 'Java 后端开发工程师（资深）' }).first();
  await updatedJobCard.getByRole('button', { name: '关闭岗位' }).click();
  await expect(updatedJobCard.getByText('已关闭', { exact: true })).toBeVisible();
  await expect(page.getByRole('status')).toHaveCount(0);
  await updatedJobCard.getByRole('button', { name: '删除岗位 Java 后端开发工程师（资深）' }).click();
  await expect(page.getByText(/确定删除岗位/)).toBeVisible();
  await page.getByRole('button', { name: '确定删除' }).click();
  await expect(updatedJobCard).toHaveCount(0);
});

test('管理员创建和删除账号前确认，状态位于账号卡片操作区且不能操作自己', async ({ page }) => {
  await mockSession(page, 'ADMIN', 'admin');
  const managed = [
    { id: 1, username: 'admin', nickname: '用户admin', role: 'ADMIN', enabled: true, createdAt: '2026-11-19T10:00:00' },
    { id: 2, username: 'hrhr', nickname: '用户hrhr', role: 'HR', enabled: true, createdAt: '2026-11-19T10:00:00' },
  ];
  await page.route('**/api/admin/accounts**', async route => {
    const method = route.request().method();
    const url = new URL(route.request().url());
    if (method === 'GET') return route.fulfill(ok(managed));
    if (method === 'POST') {
      const input = route.request().postDataJSON();
      const account = { id: 3, username: input.username, nickname: `用户${input.username}`, role: 'ADMIN', enabled: true, createdAt: '2026-11-19T10:00:00' };
      managed.unshift(account);
      return route.fulfill(ok(account));
    }
    if (method === 'PATCH') {
      const id = Number(url.pathname.split('/').at(-2));
      const account = managed.find(item => item.id === id);
      if (!account) return route.fulfill({ status: 404, json: { code: 404, message: '账号不存在', data: null } });
      account.enabled = route.request().postDataJSON().enabled;
      return route.fulfill(ok(account));
    }
    if (method === 'DELETE') {
      const id = Number(url.pathname.split('/').at(-1));
      const index = managed.findIndex(account => account.id === id);
      if (index < 0) return route.fulfill({ status: 404, json: { code: 404, message: '账号不存在', data: null } });
      managed.splice(index, 1);
      return route.fulfill(ok(null));
    }
    return route.continue();
  });

  await page.goto('/admin');
  const navigation = page.getByRole('navigation', { name: '主导航' });
  await expect(navigation.getByRole('link', { name: '模型供应商' })).toBeVisible();
  await expect(navigation.getByRole('link', { name: '知识库管理' })).toBeVisible();
  await expect(navigation.getByRole('link', { name: '账号管理' })).toBeVisible();
  await expect(navigation.getByRole('link', { name: '个人中心' })).toBeVisible();
  const self = page.locator('article').filter({ hasText: 'admin' }).first();
  await expect(self).toHaveCSS('border-radius', '12px');
  await expect(self.getByRole('button', { name: '停用账号' })).toBeDisabled();
  await expect(self.getByRole('button', { name: '删除用户 admin' })).toBeDisabled();
  await page.getByRole('button', { name: '创建管理员' }).first().click();
  const createModal = page.getByRole('dialog', { name: '创建管理员' });
  await expect(createModal).toBeVisible();
  await expect(createModal.locator(':scope > div > div')).toHaveCSS('border-radius', '16px');
  await createModal.getByLabel('新管理员账号').fill('admin2');
  await createModal.getByLabel('初始密码').fill('MockPass#6');
  await createModal.getByRole('button', { name: '创建管理员' }).click();
  await expect(page.getByText('用户admin2')).toBeVisible();
  const hr = page.locator('article').filter({ hasText: 'hrhr' }).first();
  await hr.getByRole('button', { name: '停用账号' }).click();
  await expect(hr.getByRole('button', { name: '启用账号' })).toBeVisible();
  await expect(hr.getByText('已停用', { exact: true })).toBeVisible();
  await hr.getByRole('button', { name: '删除用户 hrhr' }).click();
  await expect(page.getByText(/该 HR 发布的岗位也会一并删除/)).toBeVisible();
  await page.getByRole('button', { name: '确定删除' }).click();
  await expect(hr).toHaveCount(0);
});

test('管理员从侧边栏进入题库管理并打开已索引的题库', async ({ page }) => {
  await mockSession(page, 'ADMIN', 'admin');
  const knowledgeBase: KnowledgeBaseItem = {
    id: 42, name: '数据库事务', category: null, originalFilename: 'transactions.pdf',
    fileSize: 2048, contentType: 'application/pdf', uploadedAt: '2026-11-19T10:00:00',
    lastAccessedAt: '2026-11-19T10:00:00', accessCount: 0, questionCount: 0,
    vectorStatus: 'COMPLETED', vectorError: null, chunkCount: 1,
    questionGenStatus: 'NONE', questionGenError: null,
  };
  await page.route('**/api/admin/accounts**', route => route.fulfill(ok([])));
  await page.route('**/api/knowledgebase/list?**', route => route.fulfill(ok([knowledgeBase])));
  await page.route('**/api/knowledgebase/42', route => route.fulfill(ok(knowledgeBase)));
  await page.route('**/api/knowledgebase/42/questions**', route => route.fulfill(ok([])));

  await page.goto('/admin');
  const stats = page.waitForResponse('**/api/knowledgebase/42/questions');
  await page.getByRole('link', { name: '题库管理', exact: true }).click();
  await expect(page.getByRole('heading', { name: '数据库事务', exact: true })).toBeVisible();
  expect((await stats).ok()).toBe(true);
  await page.getByRole('button', { name: '管理题库', exact: true }).click();
  await expect(page.getByRole('heading', { name: '题库管理 · 数据库事务' })).toBeVisible();
  await expect(page.getByRole('button', { name: '手动新增', exact: true })).toBeVisible();
});

test('从弹窗字段拖选到遮罩松手时保留填写内容', async ({ page }) => {
  await mockSession(page, 'HR', 'hrhr');
  await page.route('**/api/profile', route => route.fulfill(ok({
    id: 2, username: 'hrhr', nickname: '用户hrhr', role: 'HR', avatarUrl: null,
  })));

  await page.goto('/profile');
  const openProfile = page.getByRole('button', { name: /个人资料/ });
  await openProfile.click();
  const dialog = page.getByRole('dialog', { name: '个人资料' });
  const nickname = dialog.getByLabel('昵称', { exact: true });
  await nickname.fill('正在编辑的昵称');
  await nickname.click();
  const field = (await nickname.boundingBox())!;
  const fieldText = { x: field.x + 32, y: field.y + field.height / 2 };
  const backdrop = { x: 8, y: 8 };

  await page.mouse.move(fieldText.x, fieldText.y);
  await page.mouse.down();
  await page.mouse.move(backdrop.x, backdrop.y, { steps: 12 });
  await page.mouse.up();
  await expect(dialog).toBeVisible();
  await expect(nickname).toHaveValue('正在编辑的昵称');

  await page.mouse.move(backdrop.x, backdrop.y);
  await page.mouse.down();
  await page.mouse.move(fieldText.x, fieldText.y, { steps: 12 });
  await page.mouse.up();
  await expect(dialog).toBeVisible();

  await page.mouse.click(backdrop.x, backdrop.y);
  await expect(dialog).toBeHidden();
  await openProfile.click();
  await expect(dialog).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
});

test('个人中心可更新账号和昵称', async ({ page }, testInfo) => {
  await mockSession(page, 'CANDIDATE', 'faj');
  let profile = { id: 3, username: 'faj', nickname: '用户faj', role: 'CANDIDATE', avatarUrl: null };
  await page.route('**/api/profile', async route => {
    if (route.request().method() === 'GET') return route.fulfill(ok(profile));
    profile = { ...profile, ...route.request().postDataJSON() };
    return route.fulfill(ok(profile));
  });
  await page.route('**/api/candidate/resume', route => route.fulfill(ok({
    id: null, candidateAccountId: 3, nickname: '用户faj', avatarUrl: null, fullName: null, gender: null,
    age: null, jobIntentions: [], skillTags: [], workExperiences: [], projectExperiences: [],
    educationExperiences: [], isPublic: true, updatedAt: null,
  })));
  await page.route('**/api/jobs/tags', route => route.fulfill(ok([])));
  await page.route('**/api/jobs', route => route.fulfill(ok([])));

  await page.goto('/profile');
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('aside').first()).toHaveCSS('width', '80px');
  await expect(page.getByRole('heading', { name: '个人中心' })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  const profileAction = page.getByRole('button', { name: /个人资料/ });
  await expect(profileAction).toBeVisible();
  await expect(profileAction).toHaveCSS('border-radius', '12px');
  await expect(page.getByRole('button', { name: /在线简历/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /修改密码/ })).toBeVisible();
  await page.screenshot({ path: testInfo.outputPath('profile-actions-mobile.png') });

  await profileAction.click();
  const profileDialog = page.getByRole('dialog', { name: '个人资料' });
  await expect(profileDialog).toBeVisible();
  await expect(profileDialog.locator('div.rounded-2xl')).toHaveCSS('opacity', '1');
  await expect(profileDialog.getByRole('button', { name: '保存资料' })).toBeInViewport();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.screenshot({ path: testInfo.outputPath('profile-details-modal-mobile.png') });
  await profileDialog.getByLabel('账号', { exact: true }).fill('faj2');
  await profileDialog.getByLabel('昵称', { exact: true }).fill('小帆');
  await profileDialog.getByRole('button', { name: '保存资料' }).click();
  await expect(page.getByRole('status')).toHaveText('个人资料已保存');

  await page.getByRole('button', { name: /修改密码/ }).click();
  const passwordDialog = page.getByRole('dialog', { name: '修改密码' });
  await expect(passwordDialog.getByText('密码至少需要 6 个字符')).toBeVisible();
});

test('登录页沿用产品卡片和控件圆角', async ({ page }) => {
  await page.route('**/api/auth/session', route => route.fulfill(ok({
    account: null, csrfToken: 'test-csrf', sharedWorkspaceEnabled: false,
  })));
  await page.goto('/');
  await expect(page.locator('.hireu-access-card')).toHaveCSS('border-radius', '16px');
  await expect(page.locator('.hireu-role-grid')).toHaveCSS('border-radius', '12px');
  await expect(page.locator('.hireu-field input').first()).toHaveCSS('border-radius', '12px');
  await expect(page.locator('.hireu-submit')).toHaveCSS('border-radius', '12px');
});

test('三种角色的主要页面适配常用视口宽度', async ({ page }) => {
  let activeRole: 'HR' | 'CANDIDATE' | 'ADMIN' = 'CANDIDATE';
  const profile = {
    id: 3, username: 'faj', nickname: '用户faj', role: 'CANDIDATE', avatarUrl: null,
    phone: null, wechat: null, greetingMessage: null,
  };
  await page.route('**/api/profile', route => route.fulfill(ok({ ...profile, role: activeRole })));
  await page.route('**/api/jobs**', route => route.fulfill(ok([])));
  await page.route('**/api/hireu/conversations**', route => route.fulfill(ok([])));
  await page.route('**/api/hr/jobs**', route => route.fulfill(ok([])));
  await page.route('**/api/hr/resumes**', route => route.fulfill(ok([])));
  await page.route('**/api/admin/accounts**', route => route.fulfill(ok([])));

  const pages = [
    { role: 'CANDIDATE', path: '/jobs' },
    { role: 'CANDIDATE', path: '/messages' },
    { role: 'CANDIDATE', path: '/profile' },
    { role: 'HR', path: '/hr' },
    { role: 'HR', path: '/hr/resumes' },
    { role: 'ADMIN', path: '/admin' },
  ] as const;
  const widths = [320, 390, 768, 1024, 1440];

  test.setTimeout(60_000);
  for (const item of pages) {
    activeRole = item.role;
    const username = item.role === 'HR' ? 'hrhr' : item.role === 'ADMIN' ? 'admin' : 'faj';
    await mockSession(page, item.role, username);
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(item.path);
    await expect(page.locator('main').first()).toBeVisible();

    for (const width of widths) {
      await page.setViewportSize({ width, height: 900 });
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    }
  }
});
