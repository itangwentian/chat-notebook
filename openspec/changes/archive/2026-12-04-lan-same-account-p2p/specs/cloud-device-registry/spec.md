# cloud-device-registry Specification

## ADDED Requirements

### Requirement: 设备心跳注册

已登录设备 SHALL 通过 `POST /v1/devices/heartbeat` 注册或刷新自身设备信息，请求体包含稳定的 `deviceId`，可选 `name` 与 `platform`。服务端 SHALL 以 `(account_id, device_id)` 幂等写入：已存在时 MUST 保留 `created_at` 并更新 `last_seen_at`，`name` 与 `platform` 仅在本次提供时更新。心跳 SHALL 把当前会话的 `device_id` 绑定为该设备，覆盖历史空值。

#### Scenario: 首次心跳

- **WHEN** 设备登录后首次携带 `deviceId` 发送心跳
- **THEN** 服务端为该账号新增一条设备记录
- **AND** 返回 204 且不返回设备详情

#### Scenario: 重复心跳

- **WHEN** 同一设备在 `name` 变更后再次发送心跳
- **THEN** 设备记录仍只有一条，`created_at` 不变，`name` 更新为新值

#### Scenario: 心跳幂等绑定会话

- **WHEN** 升级前创建的会话首次发送心跳
- **THEN** 该会话记录被绑定到请求中的 `deviceId`

### Requirement: 设备在线状态

服务端 SHALL 把同时满足“存在未吊销会话”与“`last_seen_at` 在 120 秒以内”的设备视为在线。任何携带已绑定 `deviceId` 的鉴权请求 SHALL 刷新该设备的 `last_seen_at`，包括访问令牌校验与刷新令牌流程。设备退出登录或全部会话被吊销后 MUST 立即视为离线。

#### Scenario: 最近活跃显示在线

- **WHEN** 设备存在未吊销会话且在 120 秒内发送过任意鉴权请求
- **THEN** 设备列表返回该设备 `online = true`

#### Scenario: 超时显示离线

- **WHEN** 设备超过 120 秒没有发送任何鉴权请求
- **THEN** 设备列表返回该设备 `online = false`

#### Scenario: 退出登录立即离线

- **WHEN** 一台设备退出登录或它的全部会话被吊销
- **THEN** 同一账号的其他设备查询设备列表时，该设备立即返回 `online = false`
- **AND** 设备仍保留在列表中以便重新登录

### Requirement: 设备列表

`GET /v1/devices` SHALL 只返回当前账号的设备，按 `last_seen_at` 倒序，字段包含 `deviceId`、`name`、`platform`、`createdAt`、`lastSeenAt`、`online` 与 `current`。`current` SHALL 标识发起本次请求的会话所属设备。客户端在设备列表可见期间 SHALL 至少每 30 秒自动刷新一次，使其他设备的登录与在线状态无需手动刷新即可更新。

#### Scenario: 同账号多设备

- **WHEN** 同一账号的两台设备都发送过心跳
- **THEN** 两端查询设备列表都返回这两条记录
- **AND** 各自把自己那条标记为 `current`

#### Scenario: 账号隔离

- **WHEN** 另一个账号查询设备列表
- **THEN** 不会看到本账号的任何设备

#### Scenario: 另一台设备退出登录

- **WHEN** 用户在设备 A 上保持设备列表可见，设备 B 随后退出登录
- **THEN** 设备 A 的面板在自动刷新后把设备 B 显示为离线
- **AND** 无需手动点击刷新

### Requirement: 移除设备

`DELETE /v1/devices/:deviceId` SHALL 删除该设备的全部云端会话与设备记录。删除当前设备 MUST 返回 409 `CANNOT_REMOVE_CURRENT`。移除 SHALL 只影响云端访问，不改变本机笔记，也不能阻止持有同一云端私钥的设备继续通过局域网连接。

#### Scenario: 移除其他设备

- **WHEN** 用户移除另一台设备
- **THEN** 该设备的访问令牌立即失效，后续鉴权请求返回 401
- **AND** 设备列表不再包含该设备

#### Scenario: 移除当前设备

- **WHEN** 用户尝试移除当前设备
- **THEN** 服务端返回 409，设备记录与令牌均保持不变