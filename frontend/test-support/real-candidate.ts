import { test as base, request, type APIRequestContext } from '@playwright/test';

export { expect } from '@playwright/test';

type Session = { storage: Awaited<ReturnType<APIRequestContext['storageState']>>; csrf: string };
const sessions = new Map<string, Promise<Session>>();

async function login(url: string): Promise<Session> {
  const username = process.env.HIREU_TEST_CANDIDATE_USERNAME;
  const password = process.env.HIREU_TEST_CANDIDATE_PASSWORD;
  if (!username || !password) throw new Error('Set isolated candidate credentials in HIREU_TEST_CANDIDATE_USERNAME/PASSWORD.');
  const api = await request.newContext({ baseURL: url });
  try {
    const csrf = (await (await api.get('/api/auth/session')).json()).data?.csrfToken;
    if (!csrf) throw new Error('Could not initialize the isolated HireU test session.');
    const response = await api.post('/api/auth/login', { headers: { 'X-CSRF-TOKEN': csrf },
      data: { username, password, role: 'CANDIDATE' } });
    const session = (await response.json()).data;
    if (!session?.sharedWorkspaceEnabled) throw new Error('Candidate login failed or the isolated shared workspace is disabled.');
    return { storage: await api.storageState(), csrf: session.csrfToken };
  } finally {
    await api.dispose();
  }
}

// 历史真实浏览器业务测试复用真实登录上下文；认证测试本身不使用该替身/夹具。
export const test = base.extend<{ candidateSession: Session }>({
  candidateSession: async ({ baseURL }, use) => {
    if (!baseURL) throw new Error('The candidate test requires a baseURL.');
    let session = sessions.get(baseURL);
    if (!session) {
      session = login(baseURL);
      sessions.set(baseURL, session);
    }
    await use(await session);
  },
  storageState: async ({ candidateSession }, use) => use(candidateSession.storage),
  extraHTTPHeaders: async ({ candidateSession }, use) => use({ 'X-CSRF-TOKEN': candidateSession.csrf }),
});
