import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { exec } from 'node:child_process';

const PORT = Number(process.env.PORT || process.env.DIAGNOSTICS_WEB_PORT || 7788);
const HOST = process.env.HOST || (process.env.PORT ? '0.0.0.0' : '127.0.0.1');
const LOOPBACK_ONLY = HOST === '127.0.0.1' || HOST === 'localhost';
const ALLOW_LOOPBACK_HTTP = process.env.DIAGNOSTICS_WEB_ALLOW_HTTP === '1';
/** 部署时锁定上游服务地址，客户端不再自行指定，避免被当作通用代理。 */
const LOCKED_BASE_URL = String(process.env.DIAGNOSTICS_BASE_URL || '').trim().replace(/\/+$/, '');
const __dirname = dirname(fileURLToPath(import.meta.url));
const INDEX_FILE = join(__dirname, 'index.html');
const UPSTREAM_TIMEOUT_MS = 15_000;

const server = createServer(async (request, response) => {
  try {
    if (LOOPBACK_ONLY) {
      const host = request.headers.host || '';
      if (host !== `127.0.0.1:${PORT}` && host !== `localhost:${PORT}`) {
        return sendJson(response, 403, { error: 'forbidden' });
      }
    }
    if (request.method === 'GET' && (request.url === '/' || request.url.startsWith('/?'))) {
      return sendIndex(response);
    }
    if (request.method === 'GET' && request.url === '/api/config') {
      return sendJson(response, 200, { baseUrl: LOCKED_BASE_URL });
    }
    if (request.method === 'POST' && request.url === '/api/diagnostics') {
      return handleDiagnostics(request, response);
    }
    return sendJson(response, 404, { error: 'not_found' });
  } catch {
    return sendJson(response, 500, { error: 'internal_error' });
  }
});

async function sendIndex(response) {
  try {
    const html = await readFile(INDEX_FILE);
    response.writeHead(200, {
      'content-type': 'text/html; charset=utf-8',
      'cache-control': 'no-store',
      'x-content-type-options': 'nosniff',
    });
    response.end(html);
  } catch {
    response.writeHead(500, { 'content-type': 'text/plain; charset=utf-8' });
    response.end('index.html 缺失');
  }
}

function sendJson(response, status, payload) {
  response.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'cache-control': 'no-store',
    'x-content-type-options': 'nosniff',
  });
  response.end(JSON.stringify(payload));
}

function readJson(request) {
  return new Promise((resolve, reject) => {
    let body = '';
    request.on('data', (chunk) => {
      body += chunk;
      if (body.length > 8 * 1024) {
        reject(new Error('payload_too_large'));
        request.destroy();
      }
    });
    request.on('error', reject);
    request.on('end', () => {
      try {
        resolve(JSON.parse(body || '{}'));
      } catch {
        reject(new Error('invalid_json'));
      }
    });
  });
}

/** 仅接受 HTTPS；开发测试可用 DIAGNOSTICS_WEB_ALLOW_HTTP=1 放行本机回环地址。 */
function normalizeBaseUrl(raw) {
  const value = String(raw ?? '').trim();
  if (!value) return null;
  let url;
  try {
    url = new URL(value);
  } catch {
    return null;
  }
  const loopbackHttp = ALLOW_LOOPBACK_HTTP
    && url.protocol === 'http:'
    && (url.hostname === '127.0.0.1' || url.hostname === 'localhost');
  if (url.protocol !== 'https:' && !loopbackHttp) return null;
  if (!url.hostname) return null;
  return value.replace(/\/+$/, '');
}

async function handleDiagnostics(request, response) {
  let body;
  try {
    body = await readJson(request);
  } catch (error) {
    const tooLarge = error instanceof Error && error.message === 'payload_too_large';
    return sendJson(response, tooLarge ? 413 : 400, { error: tooLarge ? 'payload_too_large' : 'invalid_request' });
  }

  const baseUrl = normalizeBaseUrl(LOCKED_BASE_URL || body.baseUrl);
  const token = typeof body.token === 'string' ? body.token.trim() : '';
  if (!baseUrl) return sendJson(response, 400, { error: 'invalid_url' });
  if (!token) return sendJson(response, 400, { error: 'missing_token' });

  let upstream;
  try {
    upstream = await fetch(`${baseUrl}/v1/admin/diagnostics`, {
      method: 'GET',
      redirect: 'error',
      headers: {
        'x-admin-token': token,
        accept: 'application/json',
      },
      signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
    });
  } catch (error) {
    if (error instanceof Error && error.name === 'TimeoutError') {
      return sendJson(response, 504, { error: 'timeout' });
    }
    return sendJson(response, 502, { error: 'network' });
  }

  const text = await upstream.text();
  response.writeHead(upstream.status, {
    'content-type': upstream.headers.get('content-type') || 'application/json; charset=utf-8',
    'cache-control': 'no-store',
    'x-content-type-options': 'nosniff',
  });
  response.end(text);
}

server.on('error', (error) => {
  if (error && error.code === 'EADDRINUSE') {
    console.error(`端口 ${PORT} 已被占用，可用 DIAGNOSTICS_WEB_PORT 指定其他端口。`);
  } else {
    console.error('维测看板启动失败。');
  }
  process.exit(1);
});

server.listen(PORT, HOST, () => {
  const url = `http://127.0.0.1:${PORT}`;
  console.log(`维测看板已启动：${LOOPBACK_ONLY ? url : `${HOST}:${PORT}`}（Ctrl+C 停止）`);
  if (!LOOPBACK_ONLY || process.env.DIAGNOSTICS_WEB_NO_OPEN === '1') return;
  const opener = process.platform === 'win32'
    ? `start "" "${url}"`
    : process.platform === 'darwin'
      ? `open "${url}"`
      : `xdg-open "${url}"`;
  exec(opener, () => {});
});