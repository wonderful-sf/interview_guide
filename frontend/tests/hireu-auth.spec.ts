import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const password = `Test!${randomUUID()}`;
const minimumPassword = 'Ab1234';
const accountName = (role: string) => `check_${role}_${randomUUID().slice(0, 8)}`;

async function csrf(request: APIRequestContext) {
  const response = await request.get('/api/auth/session');
  expect(response.ok()).toBeTruthy();
  return (await response.json()).data.csrfToken as string;
}

async function fill(page: Page, username: string, secret = password) {
  await page.getByLabel('账号', { exact: true }).fill(username);
  await page.getByLabel('密码', { exact: true }).fill(secret);
}

async function register(page: Page, username: string, role: string, secret = password) {
  await page.getByRole('radio', { name: role, exact: true }).check();
  await fill(page, username, secret);
  await page.getByRole('button', { name: '注册 HireU' }).click();
  await expect(page.getByRole('heading', { name: '账号已创建' })).toBeVisible();
  await page.getByRole('link', { name: '返回登录' }).click();
}

test('求职者注册、登录原版格局、刷新及退出', async ({ page, context }, testInfo) => {
  const username = accountName('candidate');
  await page.goto('/interview-hub');
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByRole('radio')).toHaveCount(3);
  await expect(page.getByText('3种身份，共用一个入口。', { exact: true })).toHaveCount(0);
  for (const width of [1440, 1024, 768, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    await expect(page.getByRole('button', { name: '登录 HireU' })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    if (width === 1440 || width === 390) {
      await page.screenshot({ path: testInfo.outputPath(`login-${width}.png`), animations: 'disabled' });
    }
  }
  await page.getByRole('link', { name: '注册账号' }).click();
  await expect(page.getByRole('radio')).toHaveCount(2);
  await expect(page.getByRole('radio', { name: '平台管理员' })).toHaveCount(0);
  const passwordInput = page.getByLabel('密码', { exact: true });
  expect(await passwordInput.evaluate(input => (input as HTMLInputElement).minLength)).toBe(6);
  await passwordInput.fill('Ab123');
  expect(await passwordInput.evaluate(input => (input as HTMLInputElement).validity.tooShort)).toBe(true);
  await register(page, username, '求职者', minimumPassword);
  const previousCsrf = await csrf(page.request);
  const oldCookie = (await context.cookies()).find(c => c.name === 'HIREU_SESSION');
  expect(oldCookie?.httpOnly).toBe(true);
  expect(oldCookie?.sameSite).toBe('Lax');
  await page.getByRole('radio', { name: 'HR', exact: true }).check();
  await fill(page, username, minimumPassword);
  await page.getByRole('button', { name: '登录 HireU' }).click();
  await expect(page.getByRole('alert')).toHaveText('账号、密码或登录身份不正确');
  await page.getByRole('radio', { name: '求职者' }).check();
  await page.getByRole('button', { name: '登录 HireU' }).click();
  await expect(page).toHaveURL(/\/history$/);
  expect((await context.cookies()).find(c => c.name === 'HIREU_SESSION')?.value).not.toBe(oldCookie?.value);
  expect(await csrf(page.request)).not.toBe(previousCsrf);
  const nav = page.getByRole('navigation', { name: '主导航' });
  await expect(nav.getByRole('link')).toHaveCount(8);
  const sharedWorkspace = process.env.HIREU_TEST_SHARED === 'true';
  expect((await page.request.get('/api/interview-schedule')).status()).toBe(sharedWorkspace ? 200 : 403);
  if (sharedWorkspace) {
    await nav.getByRole('link', { name: '模拟面试' }).click();
    await expect(page).toHaveURL(/\/interview-hub$/);
  } else {
    await expect(page.getByText('当前未开放旧版共享资料。', { exact: false })).toBeVisible();
  }
  await page.reload();
  await expect(nav).toBeVisible();
  await page.goto('/admin');
  await expect(page).toHaveURL(/\/history$/);
  await page.getByRole('button', { name: '打开账号菜单' }).click();
  await page.getByRole('button', { name: '退出登录' }).click();
  await expect(page).toHaveURL(/\/$/);
  expect((await page.request.get('/api/interview-schedule')).status()).toBe(401);
});

test('HR 与管理员分别进入空侧栏，不能直访求职者 API', async ({ page }) => {
  const username = accountName('hr');
  await page.goto('/register');
  await register(page, username, 'HR');
  await expect(page.getByRole('radio', { name: 'HR', exact: true })).toBeChecked();
  await fill(page, username);
  await page.getByRole('button', { name: '登录 HireU' }).click();
  await expect(page.getByRole('heading', { name: 'HR工作台' })).toBeVisible();
  const nav = page.getByRole('navigation', { name: '主导航' });
  await expect(nav.getByRole('link')).toHaveCount(0);
  await page.goto('/history');
  await expect(page).toHaveURL(/\/hr$/);
  expect((await page.request.get('/api/resumes')).status()).toBe(403);
  await page.getByRole('button', { name: '打开账号菜单' }).click();
  await page.getByRole('button', { name: '退出登录' }).click();
  const adminUsername = process.env.HIREU_TEST_ADMIN_USERNAME;
  const adminPassword = process.env.HIREU_TEST_ADMIN_PASSWORD;
  if (!adminUsername || !adminPassword) throw new Error('Set credentials for the isolated bootstrap admin.');
  await page.getByRole('radio', { name: '平台管理员', exact: true }).check();
  await fill(page, adminUsername, adminPassword);
  await page.getByRole('button', { name: '登录 HireU' }).click();
  await expect(page).toHaveURL(/\/admin$/);
  await expect(page.getByRole('heading', { name: '平台管理员工作台' })).toBeVisible();
  await expect(nav.getByRole('link')).toHaveCount(0);
  expect((await page.request.get('/api/resumes')).status()).toBe(403);
});

test('后端拒绝匿名、无 CSRF 注册、管理员自注册与重复账号', async ({ request }) => {
  expect((await request.get('/api/resumes')).status()).toBe(401);
  const username = accountName('api');
  const data = { username, password, role: 'ADMIN' };
  expect((await request.post('/api/auth/register', { data })).status()).toBe(403);
  const headers = { 'X-CSRF-TOKEN': await csrf(request) };
  const register = async (role: string, name = username) => (await request.post('/api/auth/register', {
    headers, data: { ...data, username: name, role },
  })).json();
  expect((await register('ADMIN')).code).toBe(403);
  expect((await register('HR')).code).toBe(200);
  expect((await register('CANDIDATE', username.toUpperCase())).code).toBe(400);
});
