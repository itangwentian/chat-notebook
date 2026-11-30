# 任务

## 1. 服务端设备注册表

- [x] 1.1 `server/src/db.ts` 新增迁移 v2：`devices` 表、`sessions.device_id` 与索引。
- [x] 1.2 `server/src/auth.ts` 新增 `heartbeat`、`listDevices`、`removeDevice`；鉴权请求刷新设备 `last_seen_at`。
- [x] 1.3 `server/src/app.ts` 新增 `POST /v1/devices/heartbeat`、`GET /v1/devices`、`DELETE /v1/devices/:deviceId`。
- [x] 1.4 新增 `server/test/devices.test.ts` 并保证 `npm test` 通过。

## 2. 客户端设备标识

- [x] 2.1 新增 `DeviceIdentity.kt`：`deviceId()`、`devicePlatform()`、迁移 `stableDeviceCode`/`deviceNameOf`。
- [x] 2.2 `ChatRepository` 使用 `deviceId`，并向 `LanSyncManager` 注入共享 `CloudIdentityStore`。
- [x] 2.3 新增 `DeviceIdentityTest`。

## 3. 局域网 TLS 身份

- [x] 3.1 `okhttp-tls` 提升为 `implementation`。
- [x] 3.2 `CloudIdentityStore.keyPair()`。
- [x] 3.3 `LanIdentity.fromCloud(pair, accountId)`；删除 AndroidKeyStore 加载逻辑。
- [x] 3.4 重写 `LanIdentityTest`（指纹一致、同身份同指纹、不同身份不同指纹）。

## 4. NSD 发现

- [x] 4.1 新增 `LanDiscovery.kt` 与可单测的 `LanPeerDirectory`。
- [x] 4.2 清单新增 `CHANGE_WIFI_MULTICAST_STATE`，删除 `CAMERA`。
- [x] 4.3 新增 `LanPeerDirectoryTest`。

## 5. 会话编排

- [x] 5.1 `LanSyncProtocol` 新增 `Hello` 帧与校验函数，链路版本 5。
- [x] 5.2 重写 `LanSyncManager`：单监听 + NSD 广播端口 + deviceId 发起方判定 + Hello 校验。
- [x] 5.3 删除配对状态机、信任表、host 记忆与 `lanPort` 调用。

## 6. 移除配对与相机入口

- [x] 6.1 改写 `LanSyncPanel`（状态、暂停、立即同步、已发现设备），启用设置入口。
- [x] 6.2 `PairingQr` 仅保留 `displayText`；删除 `LANPairing.kt` 及相关测试。
- [x] 6.3 更新隐私政策、`LegalScreens`、`README`、`ABOUT`。

## 7. 云端设备列表

- [x] 7.1 `CloudApi` 新增 `heartbeat`/`devices`/`removeDevice`。
- [x] 7.2 `CloudSyncManager`/`CloudSyncScheduler` 接入心跳与设备接口。
- [x] 7.3 `CloudSyncPanel` 展示设备在线状态与移除入口，旧服务端回退 sessions。

## 8. 验证

- [x] 8.1 `server` 执行 `npm test`。
- [x] 8.2 执行 `gradlew.bat :app:testDebugUnitTest :app:assembleDebug`。
- [x] 8.3 执行 `npx --yes @fission-ai/openspec@2.0.0 validate --all --strict --no-interactive`。
- [ ] 8.4 双真机局域网手测（发现、文本同步、附件不过服务器、暂停恢复、无身份不可用）。