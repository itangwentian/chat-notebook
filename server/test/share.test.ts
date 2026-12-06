import type { FastifyInstance } from 'fastify';
import { afterEach, describe, expect, it } from 'vitest';
import {
  authHeaders,
  conversation,
  createIdentity,
  createTestContext,
  deleteAccount,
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

async function putNote(
  ctx: TestContext,
  token: string,
  id: string,
  payload: Record<string, unknown>,
  options: { createOnly?: boolean; baseDigest?: string | null } = { createOnly: true },
) {
  const { raw, digest } = serialized(payload);
  const response = await ctx.app.inject({
    method: 'PUT',
    url: `/v1/sync/notes/${id}`,
    headers: noteHeaders({
      token,
      digest,
      ...(options.createOnly ? { createOnly: true } : { baseDigest: options.baseDigest ?? null }),
    }),
    payload: raw,
  });
  expect(response.statusCode, response.body).toBe(200);
  return digest;
}

describe('分享链接生命周期', () => {
  it('从未分享时状态无链接，开启分享生成首个链接并可公开访问', async () => {
    const { ctx, token } = await ready();
    await putNote(ctx, token, 'note-1', conversation('note-1', { title: '旅行笔记' }));

    const before = await ctx.app.inject({ method: 'GET', url: '/v1/share/note-1', headers: authHeaders(token) });
    expect(before.statusCode).toBe(200);
    expect(before.json()).toEqual({ token: null, url: null, enabled: false, sessionSynced: true });

    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-1', headers: authHeaders(token) });
    expect(created.statusCode, created.body).toBe(200);
    const link = created.json() as { token: string; url: string; enabled: boolean; sessionSynced: boolean };
    expect(link.enabled).toBe(true);
    expect(link.url).toMatch(new RegExp(`/share/${link.token}$`));

    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode, page.body).toBe(200);
    expect(page.headers['content-type']).toContain('text/html');
    expect(page.body).toContain('旅行笔记');
    expect(page.body).toContain('你好');
  });

  it('远端尚无内容时也可开启分享，首次同步后自动可访问最新版本', async () => {
    const { ctx, token } = await ready();
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/pending-note', headers: authHeaders(token) });
    expect(created.statusCode, created.body).toBe(200);
    const link = created.json() as { token: string; enabled: boolean; sessionSynced: boolean };
    expect(link.enabled).toBe(true);
    // 尚未同步时链接已存在，但访客页暂无内容。
    expect(link.sessionSynced).toBe(false);
    const emptyPage = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(emptyPage.statusCode).toBe(404);

    await putNote(ctx, token, 'pending-note', conversation('pending-note', { title: '稍后同步' }));
    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode, page.body).toBe(200);
    expect(page.body).toContain('稍后同步');
    expect(page.body).toContain('你好');
  });

  it('同步新版本后访客页直接展示服务器最新内容', async () => {
    const { ctx, token } = await ready();
    const firstDigest = await putNote(ctx, token, 'note-live', conversation('note-live', { title: '旧标题' }));
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-live', headers: authHeaders(token) });
    const link = created.json() as { token: string };

    const updated = conversation('note-live', { title: '新标题' });
    (updated.messages as Array<Record<string, unknown>>)[0].currentContent = '更新后的内容';
    await putNote(ctx, token, 'note-live', updated, { createOnly: false, baseDigest: firstDigest });

    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode, page.body).toBe(200);
    expect(page.body).toContain('新标题');
    expect(page.body).toContain('更新后的内容');
  });

  it('分享列表只返回现行链接及其开关状态', async () => {
    const { ctx, token } = await ready();
    await putNote(ctx, token, 'note-a', conversation('note-a'));
    await putNote(ctx, token, 'note-b', conversation('note-b'));
    await putNote(ctx, token, 'note-c', conversation('note-c'));

    const empty = await ctx.app.inject({ method: 'GET', url: '/v1/shares', headers: authHeaders(token) });
    expect(empty.statusCode, empty.body).toBe(200);
    expect(empty.json()).toEqual({ shares: [] });

    await ctx.app.inject({ method: 'POST', url: '/v1/share/note-a', headers: authHeaders(token) });
    await ctx.app.inject({ method: 'POST', url: '/v1/share/note-b', headers: authHeaders(token) });
    await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-b/enable',
      headers: authHeaders(token),
      payload: { enabled: false },
    });

    const listed = await ctx.app.inject({ method: 'GET', url: '/v1/shares', headers: authHeaders(token) });
    expect(listed.statusCode, listed.body).toBe(200);
    const shares = (listed.json() as { shares: Array<{ sessionId: string; enabled: boolean }> }).shares;
    expect(new Map(shares.map((item) => [item.sessionId, item.enabled]))).toEqual(
      new Map([
        ['note-a', true],
        ['note-b', false],
      ]),
    );

    const anonymous = await ctx.app.inject({ method: 'GET', url: '/v1/shares' });
    expect(anonymous.statusCode).toBe(401);
  });

  it('停止后链接不可访问，重新开启恢复同一链接', async () => {
    const { ctx, token } = await ready();
    await putNote(ctx, token, 'note-2', conversation('note-2'));
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-2', headers: authHeaders(token) });
    const link = created.json() as { token: string; url: string };

    const stopped = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-2/enable',
      headers: authHeaders(token),
      payload: { enabled: false },
    });
    expect(stopped.statusCode).toBe(200);
    expect(stopped.json()).toMatchObject({ token: link.token, enabled: false });

    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode).toBe(404);
    expect(page.headers['content-type']).toContain('text/html');
    expect(page.body).toContain('对方已停止分享该内容');

    const reopened = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-2/enable',
      headers: authHeaders(token),
      payload: { enabled: true },
    });
    expect(reopened.statusCode).toBe(200);
    expect(reopened.json()).toMatchObject({ token: link.token, url: link.url, enabled: true });

    const pageAgain = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(pageAgain.statusCode).toBe(200);
  });

  it('分享中换链：新链接可读、旧链接永久失效且开关保持开启', async () => {
    const { ctx, token } = await ready();
    await putNote(ctx, token, 'note-3', conversation('note-3'));
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-3', headers: authHeaders(token) });
    const oldLink = created.json() as { token: string };

    const regenerated = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-3/regenerate',
      headers: authHeaders(token),
    });
    expect(regenerated.statusCode, regenerated.body).toBe(200);
    const newLink = regenerated.json() as { token: string; enabled: boolean };
    expect(newLink.token).not.toBe(oldLink.token);
    expect(newLink.enabled).toBe(true);

    expect((await ctx.app.inject({ method: 'GET', url: `/share/${newLink.token}` })).statusCode).toBe(200);
    const expiredPage = await ctx.app.inject({ method: 'GET', url: `/share/${oldLink.token}` });
    expect(expiredPage.statusCode).toBe(404);
    expect(expiredPage.body).toContain('该分享链接已失效');

    // 停止再恢复新链接，不影响旧链接的永久失效。
    await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-3/enable',
      headers: authHeaders(token),
      payload: { enabled: false },
    });
    await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-3/enable',
      headers: authHeaders(token),
      payload: { enabled: true },
    });
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${newLink.token}` })).statusCode).toBe(200);
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${oldLink.token}` })).statusCode).toBe(404);
  });

  it('已停止时换链：新链接继承停止状态，重新开启后才可访问', async () => {
    const { ctx, token } = await ready();
    await putNote(ctx, token, 'note-4', conversation('note-4'));
    await ctx.app.inject({ method: 'POST', url: '/v1/share/note-4', headers: authHeaders(token) });
    await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-4/enable',
      headers: authHeaders(token),
      payload: { enabled: false },
    });

    const regenerated = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-4/regenerate',
      headers: authHeaders(token),
    });
    const newLink = regenerated.json() as { token: string; enabled: boolean };
    expect(newLink.enabled).toBe(false);
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${newLink.token}` })).statusCode).toBe(404);

    await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-4/enable',
      headers: authHeaders(token),
      payload: { enabled: true },
    });
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${newLink.token}` })).statusCode).toBe(200);
  });

  it('分享接口要求登录', async () => {
    const { ctx } = await ready();
    for (const [method, url] of [
      ['GET', '/v1/share/note-1'],
      ['POST', '/v1/share/note-1'],
      ['POST', '/v1/share/note-1/enable'],
      ['POST', '/v1/share/note-1/regenerate'],
    ] as const) {
      const response = await ctx.app.inject({ method, url });
      expect(response.statusCode, `${method} ${url}`).toBe(401);
    }
  });

  it('不存在的分享链接返回 404 且不泄露差异', async () => {
    const { ctx } = await ready();
    const missing = await ctx.app.inject({ method: 'GET', url: '/share/does-not-exist' });
    expect(missing.statusCode).toBe(404);
    expect(missing.json()).toMatchObject({ code: 'not_found' });
  });
});

describe('访客页渲染', () => {
  it('只展示未删除消息文字，保留格式与换行，不渲染附件且正确转义', async () => {
    const { ctx, token } = await ready();
    const payload = conversation('note-5', {
      title: '格式<测试>',
      messages: [
        {
          id: 'note-5-m1',
          role: 'user',
          rawContent: '你好',
          currentContent: '你好',
          contentVersion: 1,
          createdAt: 1_700_000_000_000,
          updatedAt: 1_700_000_000_000,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
        },
        {
          id: 'note-5-m2',
          role: 'user',
          rawContent: '带格式',
          currentContent: '带格式',
          contentVersion: 1,
          createdAt: 1_700_000_000_001,
          updatedAt: 1_700_000_000_001,
          isDeleted: false,
          formatSegments: [
            { text: '加粗', formatId: 'bold' },
            { text: '红色', formatId: 'red' },
            { text: '划掉', formatId: 'strikethrough+italic' },
          ],
          attachments: [],
        },
        {
          id: 'note-5-m3',
          role: 'user',
          rawContent: '第一行\n第二行',
          currentContent: '第一行\n第二行',
          contentVersion: 1,
          createdAt: 1_700_000_000_002,
          updatedAt: 1_700_000_000_002,
          isDeleted: false,
          formatSegments: [],
          attachments: [
            {
              id: 'image-1',
              kind: 'image',
              mimeType: 'image/jpeg',
              durationMs: 0,
              createdAt: 1_700_000_000_002,
              content: { sha256: 'a'.repeat(64), sizeBytes: 10 },
            },
          ],
        },
        {
          id: 'note-5-m4',
          role: 'user',
          rawContent: '已删除的消息',
          currentContent: '已删除的消息',
          contentVersion: 1,
          createdAt: 1_700_000_000_003,
          updatedAt: 1_700_000_000_003,
          isDeleted: true,
          formatSegments: [],
          attachments: [],
        },
        {
          id: 'note-5-m5',
          role: 'user',
          rawContent: '<script>alert(1)</script>',
          currentContent: '<script>alert(1)</script>',
          contentVersion: 1,
          createdAt: 1_700_000_000_004,
          updatedAt: 1_700_000_000_004,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
        },
        {
          id: 'note-5-m6',
          role: 'user',
          rawContent: '整段格式',
          currentContent: '整段格式',
          contentVersion: 1,
          createdAt: 1_700_000_000_005,
          updatedAt: 1_700_000_000_005,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
        },
      ],
      // 普通气泡格式保存在表情记录中，访客页需要按同样规则渲染。
      reactions: [{ messageId: 'note-5-m6', emoji: 'bold+red' }],
      // 引用预览同样需要展示，并对超长内容做两行截断；空预览表示原消息已删除。
      quotes: [
        { messageId: 'note-5-m6', quotedMessageId: 'note-5-m1', preview: '<引用>内容' },
        { messageId: 'note-5-m3', quotedMessageId: 'note-5-m4', preview: '' },
      ],
    });
    await putNote(ctx, token, 'note-5', payload);
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-5', headers: authHeaders(token) });
    const link = created.json() as { token: string };

    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode).toBe(200);
    expect(page.body).toContain('格式&lt;测试&gt;');
    // 页面把渲染后的 HTML 以 JSON 转义形式内嵌，浏览器解析后按 innerHTML 插入。
    expect(page.body).toContain('\\u003cstrong>加粗\\u003c/strong>');
    expect(page.body).toContain('color:#C62828');
    expect(page.body).toContain('\\u003cs>\\u003cem>划掉\\u003c/em>\\u003c/s>');
    expect(page.body).toContain(
      '\\u003cspan style=\\"color:#C62828\\">\\u003cstrong>整段格式\\u003c/strong>\\u003c/span>',
    );
    expect(page.body).toContain('第一行\\n第二行');
    expect(page.body).not.toContain('已删除的消息');
    expect(page.body).not.toContain('a'.repeat(64));
    expect(page.body).toContain('&lt;script&gt;alert(1)&lt;/script&gt;');
    // 引用内容按纯文本转义展示，并用 CSS 限制两行；原消息删除时有兜底文案。
    expect(page.body).toContain('&lt;引用&gt;内容');
    expect(page.body).toContain('原消息已删除');
    expect(page.body).toContain('-webkit-line-clamp: 2');
    expect(page.body).toContain('<div class="quote"></div>');
  });

  it('链接消息渲染为可点击的标题与正文卡片', async () => {
    const { ctx, token } = await ready();
    const payload = conversation('note-8', {
      title: '链接分享',
      messages: [
        {
          id: 'note-8-m1',
          role: 'user',
          rawContent: 'https://117-55-225-216.sslip.io:9443/',
          currentContent: 'https://117-55-225-216.sslip.io:9443/',
          contentVersion: 1,
          createdAt: 1_700_000_000_000,
          updatedAt: 1_700_000_000_000,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
          linkCard: {
            url: 'https://117-55-225-216.sslip.io:9443/',
            title: '全球早知道｜2026-12-06',
            siteName: '117-55-225-216.sslip.io',
            description: '今天的要点都在这里。<b>',
          },
        },
        {
          id: 'note-8-m2',
          role: 'user',
          rawContent: '详见 https://example.com/a。',
          currentContent: '详见 https://example.com/a。',
          contentVersion: 1,
          createdAt: 1_700_000_000_001,
          updatedAt: 1_700_000_000_001,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
          // 能通过同步校验但不是合法 http 地址的卡片必须被忽略，不能进入页面。
          linkCard: { url: 'http://', title: '危险卡片', siteName: '', description: '' },
        },
        {
          id: 'note-8-m3',
          role: 'user',
          rawContent: '另一个链接 https://example.com/b。后续',
          currentContent: '另一个链接 https://example.com/b。后续',
          contentVersion: 1,
          createdAt: 1_700_000_000_002,
          updatedAt: 1_700_000_000_002,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
        },
        {
          id: 'note-8-m4',
          role: 'user',
          rawContent: 'https://example.com/c',
          currentContent: 'https://example.com/c',
          contentVersion: 1,
          createdAt: 1_700_000_000_003,
          updatedAt: 1_700_000_000_003,
          isDeleted: false,
          formatSegments: [],
          attachments: [],
          linkCard: {
            url: 'https://example.com/c',
            title: '示例文章',
            siteName: '示例站点',
            description: '',
          },
        },
      ],
    });
    await putNote(ctx, token, 'note-8', payload);
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-8', headers: authHeaders(token) });
    const link = created.json() as { token: string };

    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode, page.body).toBe(200);
    // 卡片以 JSON 转义形式内嵌，展示标题、简介与可点击链接。
    expect(page.body).toContain('全球早知道｜2026-12-06');
    expect(page.body).toContain('今天的要点都在这里。&lt;b&gt;');
    expect(page.body).toContain(
      '\\u003ca class=\\"link-card\\" href=\\"https://117-55-225-216.sslip.io:9443/\\"',
    );
    expect(page.body).toContain('rel=\\"noopener noreferrer\\"');
    // 正文与卡片链接相同：链接只出现在卡片的 href 与地址行，不额外渲染原文。
    expect(page.body.split('https://117-55-225-216.sslip.io:9443/').length - 1).toBe(2);
    // 站点名与域名相同时不再重复显示网址；有独立站点名时仍展示。
    expect(page.body).not.toContain('\\u003cspan class=\\"link-site\\">117-55-225-216.sslip.io');
    expect(page.body).toContain('\\u003cspan class=\\"link-site\\">示例站点\\u003c/span>');
    // 非法链接的卡片被忽略，正文中的 http 链接仍按文字展示并转为可点击外链。
    expect(page.body).not.toContain('危险卡片');
    expect(page.body).toContain('\\u003ca href=\\"https://example.com/a\\"');
    expect(page.body).toContain('\\u003ca href=\\"https://example.com/b\\"');
    // 正文链接保持可点击，但不再使用下划线样式。
    expect(page.body).not.toContain('text-decoration: underline');
  });
it('按手动消息顺序渲染，未列出的消息按时间追加并保留链接卡片', async () => {
    const { ctx, token } = await ready();
    const base = 1_700_000_000_000;
    const message = (id: string, text: string, createdAt: number, extra: Record<string, unknown> = {}) => ({
      id,
      role: 'user',
      rawContent: text,
      currentContent: text,
      contentVersion: 1,
      createdAt,
      updatedAt: createdAt,
      isDeleted: false,
      formatSegments: [],
      attachments: [],
      ...extra,
    });
    const payload = conversation('note-order', {
      title: '手动顺序',
      messageOrder: ['note-order-m3', 'note-order-m1'],
      messages: [
        message('note-order-m1', '第一条', base),
        message('note-order-m2', '第二条', base + 1_000, {
          linkCard: {
            url: 'https://example.com/order',
            title: '示例文章',
            siteName: 'example.com',
            description: '顺序样例',
          },
        }),
        message('note-order-m3', '第三条', base + 2_000),
      ],
    });
    await putNote(ctx, token, 'note-order', payload);
    const created = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-order',
      headers: authHeaders(token),
    });
    const link = created.json() as { token: string };

    const page = await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` });
    expect(page.statusCode, page.body).toBe(200);
    const third = page.body.indexOf('第三条');
    const first = page.body.indexOf('第一条');
    const second = page.body.indexOf('第二条');
    expect(third).toBeGreaterThanOrEqual(0);
    expect(third).toBeLessThan(first);
    expect(first).toBeLessThan(second);
    expect(page.body).toContain('示例文章');
  });
});

describe('删除保护', () => {
  it('删除对话后链接永久 404，重新同步同一会话也不复活', async () => {
    const { ctx, token } = await ready();
    const digest = await putNote(ctx, token, 'note-6', conversation('note-6', { title: '待删除' }));
    const created = await ctx.app.inject({ method: 'POST', url: '/v1/share/note-6', headers: authHeaders(token) });
    const link = created.json() as { token: string };

    const deleted = await ctx.app.inject({
      method: 'DELETE',
      url: '/v1/sync/notes/note-6',
      headers: {
        ...authHeaders(token),
        'x-sync-versions': JSON.stringify({ 'device-a': 2 }),
        'x-sync-author': 'device-a',
        'if-match': digest,
      },
    });
    expect(deleted.statusCode, deleted.body).toBe(200);
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` })).statusCode).toBe(404);

    // 重新同步（恢复）同一会话：分享仍不可用，也不会自动产生新链接。
    await putNote(ctx, token, 'note-6', conversation('note-6', { title: '待删除' }), { createOnly: false });
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` })).statusCode).toBe(404);
    const status = await ctx.app.inject({ method: 'GET', url: '/v1/share/note-6', headers: authHeaders(token) });
    expect(status.json()).toEqual({ token: null, url: null, enabled: false, sessionSynced: true });
  });

  it('删除云端账户后分享链接不可访问', async () => {
    const { ctx, token } = await ready();
    const identity = createIdentity();
    await register(ctx, identity);
    const second = await login(ctx, identity);
    await putNote(ctx, second.accessToken, 'note-7', conversation('note-7'));
    const created = await ctx.app.inject({
      method: 'POST',
      url: '/v1/share/note-7',
      headers: authHeaders(second.accessToken),
    });
    const link = created.json() as { token: string };
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` })).statusCode).toBe(200);

    const removed = await deleteAccount(ctx, identity, second.accessToken);
    expect(removed.statusCode).toBe(204);
    expect((await ctx.app.inject({ method: 'GET', url: `/share/${link.token}` })).statusCode).toBe(404);
  });
});
