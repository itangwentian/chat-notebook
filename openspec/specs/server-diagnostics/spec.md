# server-diagnostics Specification

## Purpose
定义服务端的用户维测能力：记录每个会话最近活跃时间、来源 IP、客户端 App 版本与设备型号，并通过受管理员令牌保护的只读端点按账户聚合输出，供运维排查兼容性与活跃度问题。

## Requirements

### Requirement: 记录会话的设备与来源信息

服务端 SHALL 在 `sessions` 中保存每个会话最近一次请求的 `last_ip`、`app_version` 与 `device_model`。登录、刷新令牌和每次鉴权请求 SHALL 更新最近活跃时间并采集可用字段；缺失的请求头或来源地址 MUST NOT 把已有值覆盖为空。

#### Scenario: 登录时采集信息
- **WHEN** 客户端携带 `X-App-Version` 与 `X-Device-Model` 完成登录
- **THEN** 该会话记录来源 IP、App 版本、设备型号与最近活跃时间

#### Scenario: 后续请求刷新信息
- **WHEN** 已登录客户端随后携带新的版本或设备型号发起任意鉴权请求
- **THEN** 该会话的对应字段与最近活跃时间被更新

#### Scenario: 旧客户端缺省字段
- **WHEN** 旧版客户端不发送版本或型号请求头
- **THEN** 会话对应字段保持为空或保留此前采集的值，不影响请求成功

### Requirement: 管理员诊断端点

服务端 SHALL 提供 `GET /v1/admin/diagnostics`，返回按账户聚合的全部用户维测数据，包括账户标识、状态、注册时间、最近活跃时间、来源 IP、App 版本、设备型号与会话明细。端点 MUST 只在配置了 `ADMIN_TOKEN` 时可用；请求头 `X-Admin-Token` 缺失或不匹配时 MUST 返回 401；未配置令牌时 MUST 返回 404，不暴露端点存在性。响应 MUST 设置 `cache-control: no-store`。

#### Scenario: 配置令牌后拉取数据
- **WHEN** 运维在 `server.env` 配置 `ADMIN_TOKEN` 并携带正确 `X-Admin-Token` 请求端点
- **THEN** 返回 200 与全部账户的聚合维测数据，且响应禁止缓存

#### Scenario: 令牌缺失或错误
- **WHEN** 请求未携带令牌或令牌不匹配
- **THEN** 返回 401，不返回任何账户数据

#### Scenario: 未启用维测端点
- **WHEN** 服务端未配置 `ADMIN_TOKEN`
- **THEN** 端点返回 404，与不存在的资源一致

### Requirement: 维测数据最小化

维测采集与输出 MUST 只包含账户与会话的运维元数据，MUST NOT 包含笔记正文、附件内容、签名、访问令牌或刷新令牌。请求头采集值 SHALL 截断到 64 字符；令牌比较 SHALL 使用常量时间比较，避免时序侧信道。

#### Scenario: 输出不含敏感内容
- **WHEN** 运维拉取诊断数据
- **THEN** 响应只包含账户标识、状态、时间、IP、App 版本、设备型号与会话标识，不含任何笔记正文或令牌

#### Scenario: 超长请求头
- **WHEN** 客户端上报超过 64 字符的版本或型号
- **THEN** 服务端只保存截断后的前 64 字符
