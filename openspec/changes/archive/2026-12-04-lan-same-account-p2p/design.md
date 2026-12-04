# 设计：同账号私钥局域网 P2P

## 身份分层

| 标识 | 来源 | 用途 |
| --- | --- | --- |
| `accountId` | `SHA-256(云端公钥 SPKI)` 小写 hex | 账号标识、TLS 证书指纹、NSD TXT 前缀 |
| `deviceId` | `stableDeviceCode(ANDROID_ID)`，不可用时持久化随机 UUID | 设备注册表主键、发起方判定、记录追踪 id |
| TLS 证书 | `HeldCertificate.Builder().keyPair(云端 KeyPair)` 运行时生成 | 双向 TLS；两端证书相同，只验证“持有同一私钥” |

`deviceId` 不写入证书，由 TLS 通道内的 Hello 帧自证；TLS 通道保证其完整性。信任模型是“持有同一私钥 = 同账号合法设备”。

## 发现与连接

```
bind(port=0) -> listener.localPort
NSD advertise(_chatnotebook._tcp., port=localPort, TXT v=1,a=<accountId 前16位>,d=<deviceId>,n=<name>)
NSD browse -> resolve -> List<LanPeer(deviceId,name,address,port,lastSeen)>
本地 deviceId < 对端 deviceId  => 主动连接并作为 initiator
否则                          => 只等待对方连入（单监听 accept）
```

- 删除 `lanPort(a,b)` 与“每对设备一个监听端口”，避免共享私钥导致的端口冲突。
- 发起方规则在 `deviceId` 上比较，两端结论一致，天然避免双向重复连接。
- 入站校验：`hello.accountId == 本地 accountId`、`hello.deviceId != 本地 deviceId`、`hello.deviceId < 本地 deviceId`，否则关闭。
- 对端 TTL 120s：NSD 丢失事件 + 每 30s 定时清理双保险。

## 协议版本

- 云端 manifest 协议保持 `SYNC_PROTOCOL = 4` / `LAN_SYNC_VERSION = 4`，记录格式不变。
- 新增链路首帧 `Hello { deviceId, name, accountId, protocol = 5 }`，仅用于局域网身份交换。
- Hello 通过后沿用既有 `SyncEpoch` 握手与并集合并流程。

## 附件边界

- 云端 `receive(allowMissingAttachments = true)` 只合并附件元数据（文件名、SHA-256、大小、MIME、时长），字节不上传。
- 附件字节只在同账号设备同时在线且同一局域网时经 LAN 通道传输；本变更不新增附件字节传输协议，只固化边界与通道。

## 服务端设备注册表

- 迁移 v2：`devices(account_id, device_id, name, platform, created_at, last_seen_at, PK(account_id, device_id))`，`sessions.device_id` 与索引。
- `POST /v1/devices/heartbeat`：幂等 upsert 并把当前会话绑定到 `deviceId`。
- 任何带 `deviceId` 的鉴权请求刷新 `devices.last_seen_at`；`online = now - last_seen_at <= 120s`。
- `GET /v1/devices` 返回 `deviceId/name/platform/createdAt/lastSeenAt/online/current`。
- `DELETE /v1/devices/:deviceId`：删除该设备会话与注册行；当前设备返回 409。

## 风险与取舍

- 双端相同证书的 mTLS 需真机验证；备选为 BouncyCastle 生成带 KeyUsage/EKU 的证书，接口不变。
- 部分路由器/模拟器可能屏蔽 mDNS；面板显示发现状态，本期不提供手动地址兜底。
- 共享私钥使“按设备吊销局域网访问”不可实现，只能吊销云端会话，需在文档中明示。
- MulticastLock 仅在前台且未暂停时持有。