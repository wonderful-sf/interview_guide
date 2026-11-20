import { expect, request, test, type APIRequestContext } from '@playwright/test';
import { randomUUID } from 'node:crypto';

const password = 'HireUTest#123';
const candidateName = `comm_c_${randomUUID().slice(0, 8)}`;
const hrName = `comm_h_${randomUUID().slice(0, 8)}`;

interface Session {
  api: APIRequestContext;
  csrf: string;
  username: string;
}

async function resultData<T>(response: { json: () => Promise<unknown> }) {
  const result = await response.json() as { code: number; message: string; data: T };
  expect(result.code, result.message).toBe(200);
  return result.data;
}

async function createAccount(role: 'HR' | 'CANDIDATE', username: string): Promise<Session> {
  const api = await request.newContext({ baseURL: process.env.HIREU_TEST_API });
  const first = await resultData<{ csrfToken: string }>(await api.get('/api/auth/session'));
  await resultData(await api.post('/api/auth/register', {
    headers: { 'X-CSRF-TOKEN': first.csrfToken },
    data: { username, password, role },
  }));
  const session = await resultData<{ csrfToken: string }>(await api.get('/api/auth/session'));
  const login = await resultData<{ csrfToken: string }>(await api.post('/api/auth/login', {
    headers: { 'X-CSRF-TOKEN': session.csrfToken },
    data: { username, password, role },
  }));
  return { api, csrf: login.csrfToken, username };
}

function writeHeaders(session: Session) {
  return { 'X-CSRF-TOKEN': session.csrf };
}

async function uploadResume(session: Session, name: string, buffer: Buffer) {
  return resultData<{ resume: { id: number }; duplicate: boolean }>(await session.api.post('/api/resumes/upload', {
    headers: writeHeaders(session), multipart: { file: { name, mimeType: 'text/plain', buffer } },
  }));
}

test('真实 HireU 接口验证消息、文件简历授权以及关闭沟通后继续下载已发原件', async () => {
  const hr = await createAccount('HR', hrName);
  const candidate = await createAccount('CANDIDATE', candidateName);
  const otherCandidate = await createAccount('CANDIDATE', `comm_c_${randomUUID().slice(0, 8)}`);
  const otherHr = await createAccount('HR', `comm_h_${randomUUID().slice(0, 8)}`);

  try {
    await resultData(await hr.api.put('/api/profile', {
      headers: writeHeaders(hr),
      data: { username: hrName, nickname: '联调HR', phone: '13900000001', wechat: 'hr_wechat', greetingMessage: '你好，我看了你的在线简历，想聊聊这个岗位。' },
    }));
    await resultData(await candidate.api.put('/api/profile', {
      headers: writeHeaders(candidate),
      data: { username: candidateName, nickname: '联调求职者', phone: '13900000002', wechat: 'candidate_wechat', greetingMessage: '你好，我对这个岗位感兴趣。' },
    }));

    const jobTag = `HireU-${randomUUID().slice(0, 8)}`;
    const job = await resultData<{ id: number }>(await hr.api.post('/api/hr/jobs', {
      headers: writeHeaders(hr),
      data: {
        title: '联调 Java 工程师', employmentType: 'FULL_TIME', city: '杭州',
        salaryNegotiable: true, salaryMin: null, salaryMax: null,
        experienceLevel: 'UNLIMITED', educationLevel: 'BACHELOR',
        skillTags: ['Java', jobTag], description: '临时联调岗位。',
      },
    }));

    await resultData(await candidate.api.put('/api/candidate/resume', {
      headers: writeHeaders(candidate),
      data: {
        fullName: '联调姓名', gender: 'UNDISCLOSED', age: 26,
        jobIntentions: ['Java工程师'], skillTags: ['Java', 'PostgreSQL'], isPublic: true,
        workExperiences: [{ company: '联调公司', position: '后端工程师', startDate: '2023-07-01', endDate: null, current: true, description: '负责服务开发。' }],
        projectExperiences: [{ name: 'HireU', role: '后端开发', startDate: '2024-01-01', endDate: null, technologies: ['Java'], description: '实现沟通服务。' }],
        educationExperiences: [{ school: '华南师范大学', major: '计算机', degree: '本科', startDate: '2019-09-01', endDate: '2023-06-30' }],
      },
    }));

    const found = await resultData<Array<{ candidateAccountId: number; fullName: string }>>(
      await hr.api.get('/api/hr/resumes', { params: { tag: 'Java' } }));
    expect(found).toContainEqual(expect.objectContaining({ fullName: '联调姓名' }));
    const candidateId = found.find(item => item.fullName === '联调姓名')?.candidateAccountId;
    expect(candidateId).toBeTruthy();

    const started = await resultData<{ id: number; contactStatus: string; actionsUnlocked: boolean; messages: Array<{ id: number; messageType: string; content: string }> }>(
      await hr.api.post(`/api/hireu/conversations/from-resume/${candidateId}`, {
        headers: writeHeaders(hr), data: { jobId: job.id },
      }));
    expect(started.contactStatus).toBe('LOCKED');
    expect(started.actionsUnlocked).toBe(false);
    expect(started.messages[0]).toEqual(expect.objectContaining({
      messageType: 'GREETING', content: '你好，我看了你的在线简历，想聊聊这个岗位。',
    }));
    const detailUrl = `/api/hireu/conversations/${started.id}`;
    const afterGreeting = { params: { afterMessageId: started.messages[0].id } };
    const noReplies = await resultData<{ messages: unknown[] }>(await hr.api.get(detailUrl, afterGreeting));
    expect(noReplies.messages).toEqual([]);
    const invalidCursor = await hr.api.get(detailUrl, { params: { afterMessageId: -1 } });
    expect((await invalidCursor.json()).code).toBe(400);

    const waitingResponse = await hr.api.post(`/api/hireu/conversations/${started.id}/messages`, {
      headers: writeHeaders(hr), data: { content: '再补充一条' },
    });
    expect((await waitingResponse.json()).code).toBe(400);

    const reused = await resultData<{ id: number; messages: unknown[] }>(
      await candidate.api.post(`/api/hireu/conversations/from-job/${job.id}`, { headers: writeHeaders(candidate) }));
    expect(reused.id).toBe(started.id);
    expect(reused.messages).toHaveLength(1);

    const replied = await resultData<{ actionsUnlocked: boolean; canSendMessage: boolean }>(
      await candidate.api.post(`/api/hireu/conversations/${started.id}/messages`, {
        headers: writeHeaders(candidate), data: { content: '你好，我可以介绍项目经历。' },
      }));
    expect(replied.actionsUnlocked).toBe(true);
    expect(replied.canSendMessage).toBe(true);
    const replies = await resultData<{ messages: Array<{ id: number; content: string }>; canSendMessage: boolean }>(
      await hr.api.get(detailUrl, afterGreeting));
    expect(replies.messages.map(message => message.content)).toEqual(['你好，我可以介绍项目经历。']);
    expect(replies.canSendMessage).toBe(true);
    const hrAfterReply = await resultData<unknown[]>(await hr.api.get('/api/hireu/conversations'));
    const candidateAfterReply = await resultData<unknown[]>(await candidate.api.get('/api/hireu/conversations'));
    expect(hrAfterReply).toContainEqual(expect.objectContaining({
      id: started.id, lastMessage: '你好，我可以介绍项目经历。', canSendMessage: true,
    }));
    expect(candidateAfterReply).toContainEqual(expect.objectContaining({
      id: started.id, canSendMessage: true,
    }));

    const consecutiveMessages = [
      { sender: candidate, content: '我负责过服务开发。' },
      { sender: candidate, content: '也维护过 PostgreSQL 数据库。' },
      { sender: hr, content: '项目经验符合岗位要求。' },
      { sender: hr, content: '可以约个时间进一步聊。' },
    ];
    for (const { sender, content } of consecutiveMessages) {
      const sent = await resultData<{ canSendMessage: boolean }>(await sender.api.post(`${detailUrl}/messages`, {
        headers: writeHeaders(sender), data: { content },
      }));
      expect(sent.canSendMessage).toBe(true);
    }
    const additions = await resultData<{ messages: Array<{ content: string }> }>(await hr.api.get(detailUrl, {
      params: { afterMessageId: replies.messages[0].id },
    }));
    expect(additions.messages.map(message => message.content)).toEqual(consecutiveMessages.map(message => message.content));

    await resultData(await hr.api.post(`/api/hireu/conversations/${started.id}/contacts/request`, { headers: writeHeaders(hr) }));
    const pendingContacts = await resultData<{ contactStatus: string; contacts: unknown }>(
      await candidate.api.get(`/api/hireu/conversations/${started.id}`));
    expect(pendingContacts.contactStatus).toBe('PENDING');
    expect(pendingContacts.contacts).toBeNull();
    await resultData(await candidate.api.post(`/api/hireu/conversations/${started.id}/contacts/respond`, {
      headers: writeHeaders(candidate), data: { accepted: true },
    }));
    const sharedContacts = await resultData<{ contacts: { candidatePhone: string; hrWechat: string } }>(
      await hr.api.get(`/api/hireu/conversations/${started.id}`));
    expect(sharedContacts.contacts.candidatePhone).toBe('13900000002');
    expect(sharedContacts.contacts.hrWechat).toBe('hr_wechat');

    await resultData(await candidate.api.put('/api/profile', {
      headers: writeHeaders(candidate),
      data: { username: candidateName, nickname: '联调求职者', phone: '', greetingMessage: '   ' },
    }));
    expect(await resultData(await candidate.api.get('/api/profile'))).toMatchObject({
      phone: null, wechat: 'candidate_wechat', greetingMessage: null,
    });
    await resultData(await candidate.api.put('/api/profile', {
      headers: writeHeaders(candidate),
      data: { username: candidateName, nickname: '联调求职者', wechat: '' },
    }));
    expect(await resultData(await candidate.api.get('/api/profile'))).toMatchObject({
      phone: null, wechat: null, greetingMessage: null,
    });
    expect(await resultData(await hr.api.get(detailUrl))).toMatchObject({
      contacts: { candidatePhone: null, candidateWechat: null, hrWechat: 'hr_wechat' },
    });

    await resultData(await candidate.api.put('/api/candidate/resume', {
      headers: writeHeaders(candidate),
      data: {
        fullName: null, gender: null, age: null,
        jobIntentions: ['Java工程师'], skillTags: ['Java'], isPublic: false,
        workExperiences: [], projectExperiences: [], educationExperiences: [],
      },
    }));
    expect(await resultData(await candidate.api.get('/api/candidate/resume'))).toMatchObject({
      fullName: null, gender: null, age: null, isPublic: false,
    });
    const hidden = await resultData<Array<unknown>>(await hr.api.get('/api/hr/resumes'));
    expect(hidden).not.toContainEqual(expect.objectContaining({ candidateAccountId: candidateId }));

    const fileName = '后端开发简历.txt';
    const contents = Buffer.from(`HireU 联调原文件\r\n项目经历 ${randomUUID()}\r\n`);
    expect(await resultData(await candidate.api.get('/api/resumes/files'))).toEqual([]);
    const uploaded = await uploadResume(candidate, fileName, contents);
    const duplicate = await uploadResume(candidate, fileName, contents);
    const otherUpload = await uploadResume(otherCandidate, '同内容其他账号.txt', contents);
    expect(duplicate).toMatchObject({ resume: { id: uploaded.resume.id }, duplicate: true });
    expect(otherUpload.duplicate).toBe(false);
    expect(otherUpload.resume.id).not.toBe(uploaded.resume.id);
    expect(await resultData(await candidate.api.get('/api/resumes/files'))).toEqual([
      { id: uploaded.resume.id, filename: fileName },
    ]);
    expect(await resultData(await candidate.api.get('/api/resumes'))).toMatchObject([
      { id: uploaded.resume.id, filename: fileName },
    ]);
    const otherDetail = await otherCandidate.api.get(`/api/resumes/${uploaded.resume.id}/detail`);
    expect((await otherDetail.json()).code).toBe(2001);
    expect((await hr.api.get('/api/resumes/files')).status()).toBe(403);

    const otherConversation = await resultData<{ id: number }>(await otherCandidate.api.post(
      `/api/hireu/conversations/from-job/${job.id}`, { headers: writeHeaders(otherCandidate) }));
    const otherUrl = `/api/hireu/conversations/${otherConversation.id}`;
    const beforeReply = await otherCandidate.api.post(`${otherUrl}/resume/send`, {
      headers: writeHeaders(otherCandidate), data: { resumeId: otherUpload.resume.id },
    });
    expect((await beforeReply.json()).code).toBe(400);
    await resultData(await hr.api.post(`${otherUrl}/messages`, {
      headers: writeHeaders(hr), data: { content: '你好，可以发一份简历吗？' },
    }));
    const unauthorizedShare = await otherCandidate.api.post(`${otherUrl}/resume/send`, {
      headers: writeHeaders(otherCandidate), data: { resumeId: uploaded.resume.id },
    });
    expect((await unauthorizedShare.json()).code).toBe(2001);
    expect(await resultData(await otherCandidate.api.post(`${otherUrl}/resume/send`, {
      headers: writeHeaders(otherCandidate), data: { resumeId: otherUpload.resume.id },
    }))).toMatchObject({ resumeStatus: 'SHARED', sharedResumeFilename: '同内容其他账号.txt' });

    await resultData(await hr.api.post(`${detailUrl}/resume/request`, { headers: writeHeaders(hr) }));
    const beforeConsent = await hr.api.get(`${detailUrl}/resume/file`);
    expect((await beforeConsent.json()).code).toBe(403);
    const noFile = await candidate.api.post(`${detailUrl}/resume/respond`, {
      headers: writeHeaders(candidate), data: { accepted: true },
    });
    expect((await noFile.json()).code).toBe(400);
    expect(await resultData(await candidate.api.post(`${detailUrl}/resume/respond`, {
      headers: writeHeaders(candidate), data: { accepted: true, resumeId: uploaded.resume.id },
    }))).toMatchObject({ resumeStatus: 'SHARED', resumeRequestedBy: null, sharedResumeFilename: fileName });
    expect(await resultData(await hr.api.get(detailUrl))).toMatchObject({ resumeRequestedBy: null, sharedResumeFilename: fileName });
    const sharedFile = await hr.api.get(`${detailUrl}/resume/file`);
    expect(sharedFile.ok()).toBe(true);
    expect(decodeURIComponent(sharedFile.headers()['content-disposition'])).toContain(fileName);
    expect(await sharedFile.body()).toEqual(contents);
    const unauthorizedDownload = await otherHr.api.get(`${detailUrl}/resume/file`);
    expect((await unauthorizedDownload.json()).code).toBe(404);

    await resultData(await candidate.api.delete(`/api/resumes/${uploaded.resume.id}`, { headers: writeHeaders(candidate) }));
    expect(await resultData(await candidate.api.get('/api/resumes/files'))).toEqual([]);

    await resultData(await hr.api.delete(`/api/hr/jobs/${job.id}`, { headers: writeHeaders(hr) }));
    const remainingJobs = await resultData<unknown[]>(await hr.api.get('/api/hr/jobs'));
    const published = await resultData<unknown[]>(await candidate.api.get('/api/jobs', { params: { tag: jobTag } }));
    const activeTags = await resultData<string[]>(await candidate.api.get('/api/jobs/tags'));
    expect(remainingJobs).not.toContainEqual(expect.objectContaining({ id: job.id }));
    expect(published).toEqual([]);
    expect(activeTags).not.toContain(jobTag);
    const removedJob = await candidate.api.get(`/api/jobs/${job.id}`);
    expect((await removedJob.json()).code).toBe(404);
    const startOnRemoved = await candidate.api.post(`/api/hireu/conversations/from-job/${job.id}`, {
      headers: writeHeaders(candidate),
    });
    expect((await startOnRemoved.json()).code).toBe(404);
    const retained = await resultData<{ job: { id: number; status: string }; status: string; messages: unknown[] }>(
      await hr.api.get(detailUrl));
    expect(retained.job).toMatchObject({ id: job.id, status: 'CLOSED' });
    expect(retained.status).toBe('ACTIVE');
    expect(retained.messages).toContainEqual(expect.objectContaining({ messageType: 'GREETING' }));
    const retainedFile = await hr.api.get(`${detailUrl}/resume/file`);
    expect(await retainedFile.body()).toEqual(contents);

    await resultData(await candidate.api.post(`/api/hireu/conversations/${started.id}/not-interested`, { headers: writeHeaders(candidate) }));
    const pendingClose = await resultData<{ status: string; canSendMessage: boolean; actionMessage: string }>(
      await hr.api.get(`/api/hireu/conversations/${started.id}`));
    expect(pendingClose.status).toBe('DECLINED_PENDING');
    expect(pendingClose.canSendMessage).toBe(false);
    expect(pendingClose.actionMessage).toContain('请确认');
    await resultData(await hr.api.post(`/api/hireu/conversations/${started.id}/confirm-close`, { headers: writeHeaders(hr) }));
    const hrConversations = await resultData<Array<{ id: number; status: string }>>(await hr.api.get('/api/hireu/conversations'));
    const candidateConversations = await resultData<Array<{ id: number; status: string }>>(await candidate.api.get('/api/hireu/conversations'));
    expect(hrConversations).toContainEqual(expect.objectContaining({ id: started.id, status: 'CLOSED', canSendMessage: false }));
    expect(candidateConversations).toContainEqual(expect.objectContaining({ id: started.id, status: 'CLOSED', canSendMessage: false }));
    const closedSend = await hr.api.post(`${detailUrl}/messages`, { headers: writeHeaders(hr), data: { content: '已关闭' } });
    expect((await closedSend.json()).code).toBe(400);
    expect(await (await hr.api.get(`${detailUrl}/resume/file`)).body()).toEqual(contents);
  } finally {
    await hr.api.dispose();
    await candidate.api.dispose();
    await otherCandidate.api.dispose();
    await otherHr.api.dispose();
  }
});
