import { createReadStream, statSync } from 'node:fs';
import { Readable } from 'node:stream';

// 用法：node upload-github-asset.mjs <upload-url> <apk-path> <token>
// upload-url 形如 https://uploads.github.com/repos/<owner>/<repo>/releases/<id>/assets?name=chat_notebook-<ver>.apk
const [, , url, file, token] = process.argv;

if (!url || !file || !token) {
  console.error('usage: node upload-github-asset.mjs <upload-url> <apk-path> <token>');
  process.exit(2);
}

const size = statSync(file).size;
const res = await fetch(url, {
  method: 'POST',
  headers: {
    Authorization: `Bearer ${token}`,
    'User-Agent': 'chat-notebook-release',
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Length': String(size)
  },
  body: Readable.toWeb(createReadStream(file)),
  duplex: 'half'
});

const text = await res.text();
console.log(res.status, text.slice(0, 300));
process.exit(res.ok ? 0 : 1);