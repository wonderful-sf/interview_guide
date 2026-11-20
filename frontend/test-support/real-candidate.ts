import { test as base, request, type APIRequestContext } from '@playwright/test';
import type { Role } from '../src/api/auth';

export { expect } from '@playwright/test';

type Session = { storage: Awaited<ReturnType<APIRequestContext['storageState']>>; csrf: string };
type Credentials = { username: string; password: string; role: Role };
const sessions = new Map<string, Promise<Session>>();

export async function loginTestAccount(url: string, credentials: Credentials, register = false): Promise<Session> {
  const api = await request.newContext({ baseURL: url, storageState: { cookies: [], origins: [] }, extraHTTPHeaders: {} });
  try {
    const csrf = (await (await api.get('/api/auth/session')).json()).data?.csrfToken;
    if (!csrf) throw new Error('Could not initialize the isolated HireU test session.');
    if (register) {
      const response = await api.post('/api/auth/register', { headers: { 'X-CSRF-TOKEN': csrf }, data: credentials });
      if ((await response.json()).code !== 200) throw new Error('Isolated test account registration failed.');
    }
    const response = await api.post('/api/auth/login', { headers: { 'X-CSRF-TOKEN': csrf }, data: credentials });
    const session = (await response.json()).data;
    if (session?.account?.role !== credentials.role) throw new Error('Isolated account login failed.');
    return { storage: await api.storageState(), csrf: session.csrfToken };
  } finally {
    await api.dispose();
  }
}

function fixtureTest(role: 'ADMIN' | 'CANDIDATE') {
  return base.extend<{ appSession: Session; adminApi: APIRequestContext }>({
    appSession: async ({ baseURL }, use) => {
      if (!baseURL) throw new Error('The test requires a baseURL.');
      const key = role + baseURL;
      let session = sessions.get(key);
      if (!session) {
        session = configuredSession(baseURL, role);
        sessions.set(key, session);
      }
      await use(await session);
    },
    storageState: async ({ appSession }, use) => use(appSession.storage),
    extraHTTPHeaders: async ({ appSession }, use) => use({ 'X-CSRF-TOKEN': appSession.csrf }),
    adminApi: async ({ baseURL }, use) => {
      if (!baseURL) throw new Error('The test requires a baseURL.');
      const session = await configuredSession(baseURL, 'ADMIN');
      const api = await request.newContext({ baseURL, storageState: session.storage, extraHTTPHeaders: { 'X-CSRF-TOKEN': session.csrf } });
      try { await use(api); }
      finally { await api.dispose(); }
    },
  });
}

function configuredSession(url: string, role: 'ADMIN' | 'CANDIDATE') {
  const username = process.env['HIREU_TEST_' + role + '_USERNAME'];
  const password = process.env['HIREU_TEST_' + role + '_PASSWORD'];
  if (!username || !password) throw new Error('Set isolated test credentials for ' + role + '.');
  return loginTestAccount(url, { username, password, role });
}

export const test = fixtureTest('CANDIDATE');
export const adminTest = fixtureTest('ADMIN');
