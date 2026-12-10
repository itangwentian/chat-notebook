import { readFileSync } from 'node:fs';
import type { FastifyInstance } from 'fastify';
import { afterEach, describe, expect, it } from 'vitest';
import { renderUnavailableSharePage, formatShareDay } from '../src/share';
import {
  authHeaders,
  conversation,
  createIdentity,
  createTestContext,
  login,
  noteHeaders,
  register,
  serialized,
  type TestContext,
} from './helpers';

let context: TestContext | undefined;
let app: FastifyInstance | undefined;

afterEach(async () => {
  await app?.close();
  context?.db.close();
  context = undefined;
  app = undefined;
});

async function ready(): Promise<{ ctx: TestContext; token: string }> {
  context = createTestContext();
  app = context.app;
  const identity = createIdentity();
  await register(context, identity);
  const session = await login(context, identity);
  return { ctx: context, token: session.accessToken };
}

async function putNote(ctx: TestContext, token: string, id: string, payload: Record<string, unknown>) {
  const { raw, digest } = serialized(payload);
  const response = await ctx.app.inject({
    method: 'PUT',
    url: `/v1/sync/notes/${id}`,
    headers: noteHeaders({ token, digest, createOnly: true }),
    payload: raw,
  });
  expect(response.statusCode, response.body).toBe(200);
}

describe('服务端本地化', () => {
  it('同一请求按 Accept-Language 只改变 message', async () => {
    context = createTestContext();
    app = context.app;

    const zh = await app.inject({
      method: 'GET',
      url: '/v1/sessions',
      headers: { 'accept-language': 'zh-CN,zh;q=0.9' },
    });
    const en = await app.inject({
      method: 'GET',
      url: '/v1/sessions',
      headers: { 'accept-language': 'en-US,en;q=0.9' },
    });
    const ja = await app.inject({
      method: 'GET',
      url: '/v1/sessions',
      headers: { 'accept-language': 'ja-JP' },
    });
    const fallback = await app.inject({ method: 'GET', url: '/v1/sessions' });

    expect(zh.statusCode).toBe(401);
    expect(zh.json()).toEqual({ code: 'unauthorized', message: '缺少访问令牌' });
    expect(en.json()).toEqual({ code: 'unauthorized', message: 'Missing access token' });
    expect(ja.json()).toEqual({ code: 'unauthorized', message: 'アクセストークンがありません' });
    expect(fallback.json()).toEqual({ code: 'unauthorized', message: '缺少访问令牌' });
    expect(en.json().code).toBe(zh.json().code);
    expect(ja.statusCode).toBe(zh.statusCode);
  });

  it('英文访客页使用英文语言标签与日期格式', async () => {
    const { ctx, token } = await ready();
    await putNote(ctx, token, 'note-en', conversation('note-en', { title: 'Travel' }));
    const created = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-en',
      headers: authHeaders(token),
    });
    const link = created.json() as { token: string };

    const page = await ctx.app.inject({
      method: 'GET',
      url: `/share/${link.token}`,
      headers: { 'accept-language': 'en-US' },
    });

    expect(page.statusCode, page.body).toBe(200);
    expect(page.body).toContain('<html lang="en-US">');
    expect(page.body).toContain('Travel');
    expect(page.body).toContain('new Intl.DateTimeFormat("en-US"');
    expect(page.body).toContain('month: "short"');
  });

  it('日文访客页使用日文不可访问提示', () => {
    const html = renderUnavailableSharePage('stopped', 'ja');
    expect(html).toContain('<html lang="ja-JP">');
    expect(html).toContain('共有は停止されました');
    expect(html).toContain('相手がこのコンテンツの共有を停止しました');
  });

  it('日期分组与客户端预览共享同一格式样例', () => {
    const fixture = JSON.parse(
      readFileSync(new URL('./fixtures/guest-date-formats.json', import.meta.url), 'utf8'),
    ) as { epochMillis: number; zone: string; zh: string; en: string; ja: string };

    expect(formatShareDay(fixture.epochMillis, 'zh', fixture.zone)).toBe(fixture.zh);
    expect(formatShareDay(fixture.epochMillis, 'en', fixture.zone)).toBe(fixture.en);
    expect(formatShareDay(fixture.epochMillis, 'ja', fixture.zone)).toBe(fixture.ja);
  });
});
