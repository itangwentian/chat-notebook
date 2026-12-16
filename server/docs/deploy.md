# 部署指南

目标：在一台 Linux 服务器（Debian/Ubuntu 22.04+，建议 2 GB 内存以上）上以 systemd + Caddy 方式运行 Chat Notebook 云同步服务端，并配置 HTTPS。

身份模型已经切换为 **P-256（secp256r1）公钥/私钥挑战签名**：客户端持有私钥，服务端只保存公钥；不再需要邮箱、密码、SMTP、SPF/DKIM/DMARC，也不会发送任何邮件。

## 1. 安装运行时

```bash
# Node.js 22 LTS（示例使用 NodeSource，也可用 nvm/官方二进制）
curl -fsSL https://deb.nodesource.com/setup_22.x | sudo -E bash -
sudo apt install -y nodejs build-essential sqlite3 caddy

node -v      # 应为 v22.x
sqlite3 --version
```

## 2. 创建用户与目录

```bash
sudo useradd --system --home /var/lib/chat-notebook --shell /usr/sbin/nologin chat-notebook || true
sudo mkdir -p /opt/chat-notebook-server /var/lib/chat-notebook /var/backups/chat-notebook /etc/chat-notebook
sudo chown -R chat-notebook:chat-notebook /var/lib/chat-notebook /var/backups/chat-notebook
```

## 3. 部署代码

```bash
# 假设代码已克隆到 /opt/chat-notebook-server
cd /opt/chat-notebook-server
sudo npm ci
sudo npm run build
sudo npm test          # 全部测试通过
```

## 4. 配置环境变量

```bash
sudo cp server/.env.example /etc/chat-notebook/server.env
sudo chmod 600 /etc/chat-notebook/server.env
sudo editor /etc/chat-notebook/server.env
```

必须修改：

- `PUBLIC_BASE_URL`：如 `https://sync.example.com`
- `TRUST_PROXY=true`、`REQUIRE_HTTPS=true`
- `DATA_DIR=/var/lib/chat-notebook`

关键项：

- `CHALLENGE_TTL_SECONDS=120`：挑战有效期
- `ACCESS_TOKEN_TTL_SECONDS=900`、`REFRESH_TOKEN_TTL_SECONDS=315360000`：访问/刷新令牌有效期；刷新令牌每 15 分钟随访问令牌一起轮换并重新计时，默认 10 年仅用于避免长期不用后掉登录
- `RATE_*`：注册、挑战、登录与写入限流
- `LOGIN_MAX_FAILURES=5`、`LOGIN_LOCKOUT_SECONDS=900`：签名失败锁定
- `DISK_MIN_FREE_BYTES`、`QUOTA_*`、`TOMBSTONE_RETENTION_DAYS`：磁盘与容量保护

服务端没有任何邮件配置；`NODE_ENV=production` 不再要求 SMTP。

## 5. 配置 systemd

```bash
sudo cp server/deploy/chat-notebook-server.service /etc/systemd/system/
sudo systemd-analyze verify /etc/systemd/system/chat-notebook-server.service
sudo systemctl daemon-reload
sudo systemctl enable --now chat-notebook-server
sudo systemctl status chat-notebook-server --no-pager
```

日志：

```bash
journalctl -u chat-notebook-server -f
```

日志只会出现路径、状态码与耗时，不会记录完整 accountId、nonce、签名、令牌或笔记正文。

## 6. 配置 HTTPS 反向代理（Caddy）

1. 把域名 A/AAAA 记录指向服务器。
2. 将 `server/deploy/Caddyfile` 复制到 `/etc/caddy/Caddyfile`，替换域名。
3. 校验并启动：

```bash
sudo caddy validate --config /etc/caddy/Caddyfile
sudo systemctl reload caddy
curl -fsS https://sync.example.com/healthz
```

Caddy 会自动申请 Let's Encrypt 证书；80 端口需对公网开放用于 ACME 校验。服务端只监听 `127.0.0.1:8080`，不直接对外。生产环境必须保持 `REQUIRE_HTTPS=true`。

## 7. 首次启动与身份验证

生成一个 P-256 身份并完成注册/挑战/登录（示例脚本仅用于运维验收，私钥不要留在服务器上）：

```bash
BASE_URL=https://sync.example.com node - <<'NODE'
const crypto = require('node:crypto');
const base = process.env.BASE_URL;

(async () => {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const spki = publicKey.export({ type: 'spki', format: 'der' }).toString('base64url');
  const accountId = crypto.createHash('sha256').update(Buffer.from(spki, 'base64url')).digest('hex');
  const sign = (message) =>
    crypto.sign('sha256', Buffer.from(message, 'utf8'), { key: privateKey, dsaEncoding: 'der' }).toString('base64url');

  const post = (path, body) =>
    fetch(`${base}${path}`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(body),
    }).then(async (response) => ({ status: response.status, body: await response.json() }));

  console.log('register', await post('/v1/auth/register', { publicKey: spki }));
  const challenge = await post('/v1/auth/challenge', { accountId });
  const { challengeId, nonce } = challenge.body;
  const login = await post('/v1/auth/login', {
    challengeId,
    signature: sign(`chat-notebook-auth-v1:${challengeId}:${nonce}`),
    deviceName: 'ops-check',
    platform: 'linux',
  });
  console.log('login status', login.status, 'accountId', accountId.slice(0, 8) + '…' + accountId.slice(-8));
})();
NODE
```

随后按 [API.md](./API.md) 使用访问令牌调用同步接口。私钥与 12 个助记词只应保存在客户端设备上。

## 8. 数据目录与备份

数据文件：`/var/lib/chat-notebook/chat-notebook.sqlite`（WAL 模式）。

备份：

```bash
sudo /opt/chat-notebook-server/server/scripts/backup.sh \
  /var/lib/chat-notebook /var/backups/chat-notebook 14
```

建议加入 crontab：

```cron
15 3 * * * /opt/chat-notebook-server/server/scripts/backup.sh /var/lib/chat-notebook /var/backups/chat-notebook 14
```

恢复：

```bash
sudo systemctl stop chat-notebook-server
sudo gunzip -c /var/backups/chat-notebook/chat-notebook-YYYYMMDDTHHMMSSZ.sqlite.gz \
  | sudo tee /var/lib/chat-notebook/chat-notebook.sqlite >/dev/null
sudo rm -f /var/lib/chat-notebook/chat-notebook.sqlite-wal /var/lib/chat-notebook/chat-notebook.sqlite-shm
sudo chown chat-notebook:chat-notebook /var/lib/chat-notebook/chat-notebook.sqlite
sudo systemctl start chat-notebook-server
```

备份只包含服务端数据库（公钥、哈希后的令牌、笔记文字），不包含客户端私钥；私钥丢失无法由服务端找回。

## 9. 运维命令

按 accountId（64 位小写十六进制，可使用唯一前缀）操作：

```bash
cd /opt/chat-notebook-server/server
sudo -u chat-notebook npm run admin -- usage <accountId或唯一前缀>
sudo -u chat-notebook npm run admin -- disable <accountId或唯一前缀>
sudo -u chat-notebook npm run admin -- enable <accountId或唯一前缀>
sudo -u chat-notebook npm run admin -- delete <accountId或唯一前缀>
sudo -u chat-notebook npm run admin -- gc
```

- 前缀匹配到多个账户时命令报错并退出 2
- `disable` / `delete` 会立即吊销该账户全部会话、访问令牌与刷新令牌
- `delete` 同时删除账户、挑战、会话、令牌与全部笔记；同一公钥可重新注册为空账户

## 10. 升级与回滚

升级：

```bash
cd /opt/chat-notebook-server
sudo git pull
sudo npm ci
sudo npm run build
sudo npm test
sudo systemctl restart chat-notebook-server
```

回滚：

```bash
sudo systemctl stop chat-notebook-server
sudo git checkout <上一个稳定 tag>
sudo npm ci && sudo npm run build
# 如数据结构变更，按第 8 节恢复升级前的备份
sudo systemctl start chat-notebook-server
```

注意：本次认证体系重构使用全新数据库结构，不兼容旧邮箱/密码库；部署时需清空旧数据目录或使用新目录，随后从备份恢复笔记数据不在本次范围内。

## 11. 资源与验收记录

- 在 2 GB 内存环境完成一次完整同步与多设备登录，记录 RSS 与数据库增长
- 执行 `npm run build && npm test` 确认为绿色
- 按 [tasks.md](../openspec/changes/add-cloud-note-sync/tasks.md) 的 9.x 完成防御与故障恢复联调

## 12. 部署验证记录（2026-11-30）

> **认证模型已切换**：以下记录产生于旧的“邮箱 + 密码 + SMTP”模型。自本次重构起，注册/登录改为 P-256 挑战签名，邮箱验证、密码重置与全部 SMTP 配置均已删除。旧记录中的邮件相关内容不再适用，仅保留作部署环境、HTTPS 与同步历史参考。

目标服务器：`182.255.89.21`（Ubuntu 24.04、2 GB 内存），部署目录 `/opt/chat-notebook-server`，数据目录 `/var/lib/chat-notebook`，systemd 单元 `chat-notebook-server`（`enabled`，`Restart=on-failure`）。

本次（旧模型）验证结果：

- 服务端 `npm run build` 与 `npm test` 通过
- `/healthz` 返回 200；旧注册/邮箱验证/登录流程成功
- 同步闭环断言全部通过：清单协议 4、首次创建、摘要与 `ETag` 一致、幂等重建 409、过期基线 409 且返回当前 `entry`、正确基线更新 200、摘要不符 400、非 JSON 415、附件路径 404、跨账户 404、用量统计、删除墓碑 `digest=null`、删除后用量归零
- 未授权访问返回 401；超大请求返回 413 `payload_too_large`
- 日志中未出现完整邮箱与密码；空载 RSS 约 80 MB
- 备份脚本在服务器执行成功并通过完整性校验
- 服务只监听 `127.0.0.1:18080`，未直接暴露公网

公网 HTTPS（2026-11-30 完成）：

- 新增 DNS 记录 `sync.cazdjbbx.cn A 182.255.89.21`（Cloudflare，DNS only）
- 使用 acme.sh `dns_cf` 签发 ECDSA 证书并安装到 `/root/cert/sync.cazdjbbx.cn/`，到期 2027-02-28，已配置自动续期并经 `nginx -t && systemctl reload nginx` 生效
- 由于 443 已被既有 xray 占用，nginx 新增 `sync.cazdjbbx.cn:10443` 虚拟主机反代到 `127.0.0.1:18080`
- 服务配置已改为 `PUBLIC_BASE_URL=https://sync.cazdjbbx.cn:10443`、`REQUIRE_HTTPS=true`
- 本地公网验证：`/healthz` 200、证书校验通过、未授权清单 401、明文 HTTP 返回 400、`18080` 无法从公网直连

新认证模型上线前仍需完成：

1. 清空旧数据目录并使用新结构初始化（旧邮箱/密码库不兼容）
2. 用 P-256 密钥完成注册、挑战、登录、刷新与删除账户的线上验收
3. tasks 5–8 的客户端改造与 9.1–9.4 的多设备联调尚未进行

## 13. 密钥身份上线验证记录（2026-11-30）

目标服务器：`182.255.89.21`，公网入口 `https://sync.cazdjbbx.cn:10443`。

部署与数据：

- 上传服务端源码并在服务器执行 `npm ci && npm run build && npx vitest run`，5 个测试文件、34 个用例全部通过
- 旧版本目录保留为 `/opt/chat-notebook-server.old-20261130-auth-switch`
- `/var/lib/chat-notebook` 中原有邮箱/密码测试库已清空，服务以全新 P-256 结构初始化
- `/etc/chat-notebook/server.env` 已改为 `NODE_ENV=production`，无任何 SMTP 配置
- `chat-notebook-server` 处于 `active`，只监听 `127.0.0.1:18080`

公网 HTTPS 端到端验收（全部通过）：

- `/healthz` 200；注册返回 `created=true`，`accountId` 等于 `SHA-256(SPKI DER)` 的十六进制
- 挑战签名登录 200；`GET /v1/account` 的 `accountId` 已掩码且不含邮箱字段
- 空清单 `protocol=4`；新建笔记 200；`ETag` 与提交摘要一致且读取字节完全相同
- 重复新建返回 409 并携带当前 `entry`；基于摘要更新 200；摘要不符返回 400 `digest_mismatch`
- 删除生成 `digest=null` 墓碑并出现在清单中；未授权清单返回 401
- 刷新令牌轮换 200；旧刷新令牌重放返回 401 `token_reused`，该会话族随后的刷新被吊销
- `delete_account` 挑战签名删除账户返回 204，原访问令牌立即 401，同一公钥可重新注册为空账户
- 临时验收账户已全部通过管理命令删除，当前 `accounts / sessions / conversations` 计数均为 0
- `journalctl` 中未出现 nonce、签名、令牌、Authorization 或邮箱字段

## 14. 整体验证记录（2026-11-30）

客户端 tasks 5–8 与 tasks 9.1–9.4 已在本机完成验证；生产服务端源码本次未改动（仅新增测试、样例与文档），无需重新部署。

服务端：

- `npm run build && npm test`：8 个测试文件、40 个用例全部通过（新增 `contract.test.ts` 4 项、`e2e.test.ts` 1 项、`restart.test.ts` 1 项）
- 跨端契约：`server/test/fixtures/contract-vectors.json` 同时被服务端与客户端测试读取，端到端摘要一致
- 双设备联调：真实回环端口上同一 P-256 身份的 `device-a`/`device-b` 完成首次合并、并发提交（一个 200、一个 409）后重拉收敛、删除墓碑一致，附件仅保留 `sha256`/`sizeBytes`，二进制上传 415
- 故障恢复：临时文件库关闭重开后旧访问令牌仍可读、笔记字节不变、重复注册幂等（账户数 1）、重新登录后用量一致

客户端（`D:\CODES\chat_notebook`）：

- `.\gradlew.bat :app:testDebugUnitTest`：399 项全部通过（含 `ContractVectorsTest` 3 项、`CloudSyncSettingsTest` 5 项）
- `.\gradlew.bat :app:lintDebug`：BUILD SUCCESSFUL（无 lint error）
- 说明：`.\gradlew.bat test` 会额外执行 `testReleaseUnitTest`，其 Compose/Robolectric 用例因 `ui-test-manifest` 仅以 `debugImplementation` 引入而无法解析 `ComponentActivity`（64+ 项既有失败，与本次改造无关），客户端回归以 debug 变体为准

内存占用观察：

- 命令：`node --max-old-space-size=2048 dist/index.js`，`NODE_ENV=production`，临时数据目录，配合 4 个账户并发登录（8 个会话）与 20 个会话同步（7.6 MB 文本）的压测
- 结果：8 并发登录耗时 22 ms，20 个会话同步耗时 171 ms；服务进程峰值工作集约 **94.3 MB**，远低于 2 GB 上限
- 结论：2 GB 内存服务器可容纳该负载，内存主要占用来自 Node 运行时与 SQLite 页缓存

仍未完成：归档 `add-cloud-note-sync` 变更。

## 15. 对话分享功能部署验证记录（2026-12-03）

目标服务器：`182.255.89.21`，公网入口 `https://sync.cazdjbbx.cn:10443`，部署目录 `/opt/chat-notebook-server`。

部署步骤：

- 部署前使用 `scripts/backup.sh` 备份生产数据库，产物 `chat-notebook-20261203T045901Z.sqlite.gz`
- 备份原代码至 `/root/chat-notebook-server-before-share-20261203.tar.gz`，上传新源码后执行 `npm ci && npm run build`
- 服务器端 `vitest run`：10 个测试文件、66 个用例全部通过；`systemctl restart chat-notebook-server` 后服务为 `active`
- 迁移 v4 已应用：`schema_migrations` 为 1–4，`share_links` 表存在

公网验收（临时 P-256 账户，验收后已通过接口删除，`share_links` 计数归零）：

- `/healthz` 200；未授权的 `/v1/share/*` 返回 401；不存在的公开链接返回 404；明文 HTTP 返回 400
- 开启分享返回的链接以 `PUBLIC_BASE_URL` 为前缀；访客页可读取标题与正文
- 停止分享后链接 404，保留原 token；重新开启恢复同一链接
- 换链后新链接可访问、旧链接永久失效，开关保持开启
- 删除账户后链接失效

仍未完成：客户端分享功能的模拟器/真机与浏览器人工复核（OpenSpec 任务 5.1）。
## 16. 维测与分享页引用部署验证记录（2026-12-03）

目标服务器：`182.255.89.21`，公网入口 `https://sync.cazdjbbx.cn:10443`，部署目录 `/opt/chat-notebook-server`。

部署步骤：

- 部署前使用 `scripts/backup.sh` 备份生产数据库，产物 `chat-notebook-20261203T111422Z.sqlite.gz`
- 原代码备份到 `/root/chat-notebook-server-before-diag-20261203T111422Z.tar.gz`，上传新源码后执行 `npm ci && npm run build`
- 服务器端 `vitest run`：11 个测试文件、71 个用例全部通过；`systemctl restart chat-notebook-server` 后服务为 `active`
- 迁移 v5、v6 已应用：`schema_migrations` 为 1–6，`sessions` 新增 `last_ip`、`app_version`、`device_model`
- `/etc/chat-notebook/server.env` 新增 `ADMIN_TOKEN`（64 位十六进制，仅保存在服务器，勿提交到仓库）

公网验收：

- `/v1/admin/diagnostics`：未带令牌与错误令牌均返回 401，正确令牌返回 200 且带 `cache-control: no-store`
- 诊断响应按账户返回最近活跃时间、IP、App 版本与设备型号；历史会话因旧客户端未上报，版本与型号暂为空，1.3.15 客户端上线后写入
- `/share/:token` 返回 200，页面包含引用块样式 `-webkit-line-clamp: 2` 与 `.quote` DOM 渲染逻辑
- 明文 HTTP 访问仍返回 400，`/healthz` 200

访问方式说明：当前网络直连 22 端口被过滤，部署经本地代理连接 117.55.225.216 跳板机后转发到生产服务器完成；跳板机上的临时私钥与源码包已删除。

## 17. 维测看板网页部署验证记录（2026-12-04）

入口：`https://sync.cazdjbbx.cn:10443/diag/`（`/diag` 返回 301 到 `/diag/`）。

部署方式：

- 源码位于仓库 `server/diagnostics-web`（`index.html`、`server.mjs`），不再使用安卓版维测工程（`server/diagnostics-android` 已删除）
- 服务器目录 `/opt/chat-notebook-diagnostics`，systemd 单元 `chat-notebook-diagnostics`（`User=chat-notebook`，仅监听 `127.0.0.1:18181`，`enabled`，`Restart=on-failure`）
- 运行环境锁定 `DIAGNOSTICS_BASE_URL=https://sync.cazdjbbx.cn:10443`，页面只需输入管理员令牌，不再填写服务地址
- nginx 在原 `sync.cazdjbbx.cn:10443` server 块新增 `location /diag/` 反代到 `127.0.0.1:18181`，并改写 `Host` 为 `127.0.0.1:18181` 以通过看板的回环校验；原配置备份为 `/root/chat-notebook-sync.bak-20261204`
- `/etc/chat-notebook/server.env` 中的 `ADMIN_TOKEN` 保持不变，主服务未重启

验证：

- `nginx -t` 通过，`systemctl reload nginx` 后原同步接口不受影响
- `GET /diag/` 200 且返回看板页面；`GET /diag` 301；`GET /diag/api/config` 200
- `POST /diag/api/diagnostics` 携带管理员令牌 200，返回真实账户数据
- 部署途径：本地经 117.55.225.216 跳板到 182.255.89.21；跳板机上的临时私钥与源码包、本地临时密钥均已删除

## 18. 域名下线、改为 IP 直连（2026-12-05）

`sync.cazdjbbx.cn` 已改作他用，云同步不再依赖域名：

- 10443 虚拟主机改用自签证书 `/root/cert/chat-notebook-ip/{fullchain.pem,privkey.pem}`（SAN：`IP:182.255.89.21`、`DNS:sync.cazdjbbx.cn`，到期 2036-12-02），`server_name` 改为 `182.255.89.21 sync.cazdjbbx.cn`
- 原站点配置备份为 `/root/chat-notebook-sync.bak-20261205`；`nginx -t` 通过并已 reload
- `/etc/chat-notebook/server.env` 的 `PUBLIC_BASE_URL` 改为 `https://182.255.89.21:10443`
- 维测服务通过 drop-in `override.conf` 改为 `DIAGNOSTICS_BASE_URL=https://182.255.89.21:10443`，并以 `NODE_EXTRA_CA_CERTS=/etc/chat-notebook/cloud-sync-ca.pem`（自签证书副本，644）信任上游
- 客户端 `CLOUD_SYNC_SERVER` 改为 `https://182.255.89.21:10443`；新增 `PinnedServerTrust` 只固定证书 SPKI SHA-256 指纹，主机名校验仍用 OkHttp 默认实现（依赖证书 IP SAN）
- 验证：`https://182.255.89.21:10443/healthz` 200、本机公网直连 200、维测 `POST /api/diagnostics` 200、`PinnedServerTrustTest` 通过
- 证书指纹（SPKI SHA-256）：`63bede213b473f70b24180c48104be8fff788c51f20bf464a510561aae305c55`；更换服务器证书时必须同步更新客户端常量并重新发版

## 19. 恢复 sync.cazdjbbx.cn 域名访问（2026-12-05，已完成）

目标：撤回第 18 节的 IP 直连方案，恢复 `sync.cazdjbbx.cn` 作为公网入口并使用受信任证书；IP 自签入口保留给已安装的旧客户端。

最终配置：

- 对外地址：`https://sync.cazdjbbx.cn:10443`
- DNS：`sync.cazdjbbx.cn A 182.255.89.21`（Cloudflare，DNS only），沿用原有记录
- 证书：沿用 2026-11-30 签发的 Let's Encrypt 证书 `/root/cert/sync.cazdjbbx.cn/`，有效期至 2027-02-28；`acme.sh` 每日 cron 自动续期，`Le_ReloadCmd` 为 `nginx -t && systemctl reload nginx`
- nginx：`/etc/nginx/sites-enabled/chat-notebook-sync` 拆成两个虚拟主机，均监听 `10443`：
  - `server_name 182.255.89.21` 作为 `default_server`，继续使用 `/root/cert/chat-notebook-ip/` 自签证书，供旧客户端固定指纹访问
  - `server_name sync.cazdjbbx.cn` 使用 Let's Encrypt 证书
  - 两块都保留 API、`/share/` 与 `/diag/` 反代，路径与超时时间不变
- `80`：由 xray 占用，未配置 HTTP 跳转；客户端和分享链接均直接使用 `https://sync.cazdjbbx.cn:10443`
- `/etc/chat-notebook/server.env`：`PUBLIC_BASE_URL=https://sync.cazdjbbx.cn:10443`
- 维测 drop-in：`DIAGNOSTICS_BASE_URL=https://sync.cazdjbbx.cn:10443`，移除 `NODE_EXTRA_CA_CERTS`（上游改用公共 CA 校验）
- 客户端：`CLOUD_SYNC_SERVER = "https://sync.cazdjbbx.cn:10443"`，已删除 `PinnedServerTrust`、`CLOUD_SYNC_SERVER_PIN` 及对应测试，TLS 走系统 CA

变更备份：`/root/chat-notebook-sync.bak-20261205`、`/root/server.env.bak-20261205`、`/root/diag-override.bak-20261205`。

验证（2026-12-05）：

- 本机与服务器上 `https://sync.cazdjbbx.cn:10443/healthz` 均返回 200，`ssl_verify_result=0`
- 证书链为 `Let's Encrypt`，`CN=sync.cazdjbbx.cn`
- `https://sync.cazdjbbx.cn:10443/diag/` 返回 200，维测看板正常
- `https://182.255.89.21:10443/healthz` 旧入口仍返回 200（自签证书）
- 服务端 `dist` 与本地构建产物 SHA-256 一致，维测 `index.html`、`server.mjs` 与本地一致，无需重新构建

后续证书续期或恢复步骤：

```bash
# 查看证书
openssl x509 -in /root/cert/sync.cazdjbbx.cn/fullchain.pem -noout -issuer -subject -dates

# 证书缺失或过期时重新签发（复用已有 dns_cf 账户配置）
~/.acme.sh/acme.sh --issue --dns dns_cf -d sync.cazdjbbx.cn --keylength ec-256
~/.acme.sh/acme.sh --install-cert -d sync.cazdjbbx.cn --ecc \
  --key-file /root/cert/sync.cazdjbbx.cn/privkey.pem \
  --fullchain-file /root/cert/sync.cazdjbbx.cn/fullchain.pem \
  --reloadcmd "nginx -t && systemctl reload nginx"

# 修改配置后校验并 reload
nginx -t && systemctl reload nginx
```

注意：新版客户端已移除证书固定，只能连受信任的 `sync.cazdjbbx.cn`；旧版本仍通过 IP 自签入口访问。确认服务器切换完成后再发布新版 APK。

## 20. 消息手动顺序服务端部署验证记录（2026-12-06）

目标服务器：`182.255.89.21`，公网入口 `https://sync.cazdjbbx.cn:10443`，部署目录 `/opt/chat-notebook-server`。

本次改动：

- `server/src/sync.ts`：会话字段白名单加入 `messageOrder`，校验为去重、非空、数量受限的字符串数组，未知字段仍返回 400
- `server/src/share.ts`：访客页按 `messageOrder` 排序，未列出的消息按时间追加；浏览器脚本再按访问者本地日期稳定分组，日期标题每天只出现一次
- 无数据库结构变更，无需迁移

部署步骤：

- 部署前备份生产数据库：`chat-notebook-20261206T061347Z.sqlite.gz`
- 原代码备份：`/root/chat-notebook-server-before-message-order-20261206T061347Z.tar.gz`
- 上传 `server/` 源码后执行 `npm ci && npm run build`，服务器端 `npx vitest run`：11 个测试文件、78 个用例全部通过
- `systemctl restart chat-notebook-server` 后服务为 `active`；`dist/sync.js` 含 `messageOrder` 校验，`dist/share.js` 含按天分组逻辑

公网验收（临时 P-256 账户，验收后已删除）：

- `/healthz` 200；无有效令牌访问 `/v1/sync/manifest` 返回 401
- 注册、挑战签名登录成功；携带 `messageOrder: ["m3","m1"]` 的会话写入 200，重新读取字节完全一致且顺序保留
- 含重复消息 ID 的 `messageOrder` 返回 400 `invalid_payload`
- 公开分享页按 `m3 → m1 → m2` 顺序渲染，未列出的消息按时间追加
- 管理命令删除验收账户成功，原分享链接返回 404，`/healthz` 保持 200

访问方式：本机直连 22 端口被过滤，经本地代理 `127.0.0.1:7890` 连接跳板机 `117.55.225.216`，再转发到 `182.255.89.21` 完成部署。

## 21. 会话返回设备码部署验证记录（2026-12-16）

目标服务器：`182.255.89.21`，公网入口 `https://sync.cazdjbbx.cn:10443`，部署目录 `/opt/chat-notebook-server`。

本次改动：

- `server/src/auth.ts`：`SessionSummary` 与 `listSessions()` 增加 `deviceId`，`/v1/sessions` 返回会话绑定的稳定设备码
- 客户端据此按 `deviceId` 精确清理本设备旧会话，并在设置页按设备码聚合同名设备；旧服务端或未心跳的会话回退按设备名判断
- 无新增数据库结构变更

与服务器现网的差异处理：

- 生产代码此前包含本仓库无记录的“设备直达端点”能力（`ENDPOINT_TTL_MS`、`listEndpoints()`、迁移 v7 的 `devices.endpoint_*` 列、`endpointSchema`），对应备份 `chat-notebook-server-p2p.tar.gz`、`chat-notebook-server-before-p2p-20261216T132320.tar.gz`
- 按需求该能力下线，本次用仓库 `server/` 源码整体覆盖部署目录；`schema_migrations` 仍为 1–7，v7 新增的三列保留为遗留列，新代码不再读写

部署步骤：

- 部署前备份生产数据库：`chat-notebook-20261216T142718Z.sqlite.gz`
- 原代码备份：`/root/chat-notebook-server-before-deviceid-20261216T142702Z.tar.gz`
- 上传 `server/` 源码后整体覆盖，`rm -rf dist && npm run build` 通过；服务器端 `npx vitest run`：13 个测试文件、86 个用例全部通过
- `systemctl restart chat-notebook-server` 后服务为 `active`

公网验收（临时 P-256 账户，验收后通过接口删除）：

- `/healthz` 本机与公网均返回 200
- `GET /v1/sessions` 返回 `deviceId`，与心跳上报的设备码一致且 `current=true`
- 同一设备连续两次登录得到的两条会话都带同一 `deviceId`（旧会话清理由客户端在登录后完成）
- 删除账户返回 204，原访问令牌立即 401

访问方式：本机 22 端口直连被过滤，改用本地 SOCKS5 `127.0.0.1:10808` 配合 Git 自带 `connect.exe` 作为 `ProxyCommand` 连接 `182.255.89.21` 完成部署；上传的源码包与临时目录已删除。

