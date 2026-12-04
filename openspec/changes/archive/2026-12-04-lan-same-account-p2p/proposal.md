# 同账号私钥局域网 P2P

## Why

同步原则要求：文本无条件经服务器在多设备间同步；附件字节绝不上传服务器，只在同账号设备同时在线时通过局域网 P2P 传输。

现有局域网同步依赖“扫码配对 + 一次性令牌 + 本地信任表”，在改用共享云端私钥后出现根本问题：所有设备证书指纹相同，无法区分设备，端口推导与发起方判定失效；同时扫码、相机权限和多一步人工确认都不再必要。

## What Changes

- 局域网 TLS 身份改为由云端身份私钥（P-256）运行时生成的自签证书，证书指纹等于 `accountId`；只有持有同一私钥的设备能通过双向认证。
- 删除扫码配对、相机入口、`PairingOffer` 一次性令牌、`LanTrustStore` 信任表与手动 host 记忆。
- 新增 mDNS/NSD 自动发现：同账号设备在同一局域网自动发现，广播真实监听端口。
- 新增稳定 `deviceId`：用于设备注册表、发起方判定（`deviceId` 字典序）与记录追踪；经 TLS 通道内的 Hello 帧交换校验。
- 服务端新增设备注册表与在线状态：心跳注册、设备列表、移除设备（仅吊销云端会话）。
- 明确附件边界：附件字节永不上传服务器；文本与附件元数据照常云端同步。
- 无云端身份时局域网同步不可用。

## Impact

- 增量规格：`lan-note-sync`（修改）、`lan-pairing-scan`（移除）、`local-only-privacy`（修改）、`cloud-device-registry`（新增）。
- 客户端：`app/src/main/java/com/chatnotebook/app/data/sync/`（LanIdentity、LanSyncManager、LanTransport、新增 LanDiscovery/DeviceIdentity）、`ui/LanSyncPanel.kt`、`ui/SettingsScreen.kt`、`ui/CloudSyncPanel.kt`、清单权限与隐私文案。
- 服务端：`server/src/db.ts`（迁移 v2）、`server/src/auth.ts`、`server/src/app.ts`、新增设备接口与测试。
- 兼容性：局域网协议要求双端同时升级；服务端需先部署（心跳失败会被客户端忽略）；新旧版本之间无法建立局域网连接。
- 已知边界：移除设备只能吊销云端会话与注册行，无法阻止仍持有云端私钥的设备在局域网继续连接；彻底失效需轮换云端身份，本期不实现。