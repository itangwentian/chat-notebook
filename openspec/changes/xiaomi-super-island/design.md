# Design

## Context

小米超级岛（HyperOS 3）的官方接入方式只依赖标准通知：在通知 extras 中写入 JSON 参数 `miui.focus.param`，用 Bundle 写入图片 `miui.focus.pics`，然后正常 `notify`。系统只在 HyperOS 3（焦点通知协议版本 3）且应用已获得焦点通知权限时渲染成岛，否则按普通通知展示。

现有两类提醒通知都已经集中在两个 object 中构建：

- 常驻锁屏提醒：`ReminderLockScreenNotifications.build()` 用 `NotificationCompat.Builder` 构建，由 `ReminderLockScreenService` 在轮换、亮屏刷新、跨天时反复 `show()` 更新同一通知 id。
- 到点提醒：`ReminderNotifications.show()` 用平台 `Notification.Builder` 构建，每条提醒用 `reminderId.hashCode()` 作为通知 id。

两端都不需要访问数据层，因此岛参数可以在通知构建的最后一步附加，不需要改动提醒调度、Room、设置页或同步逻辑。动机与范围见 proposal.md，行为契约见 specs/xiaomi-super-island/spec.md。

## Goals / Non-Goals

**Goals:**

- 用一个不依赖第三方 SDK、不新增清单权限的适配层，把岛参数附加到既有两类通知上。
- 能力探测有明确判定规则，探测失败、非小米设备、未授权时零副作用。
- 常驻提醒的岛内容与通知栏共用同一份文案，随既有更新路径自动同步。
- 岛参数构建保持纯函数，可在单元测试中校验 JSON 结构与转义。

**Non-Goals:**

- 不接入 MIPUSH 推送通道、不使用 RemoteViews 自定义状态栏、不实现岛上按钮动作（`miui.focus.actions`）与拖拽分享（`shareData`）。
- 不封装 OPPO / vivo / 荣耀等其他厂商的灵动岛能力。
- 不新增设置项，不提供「关闭岛显示」的独立开关；岛显示跟随既有提醒开关与系统焦点通知权限。
- 不改变通知 id、渠道、轮换窗口与触发调度。

## Decisions

### 1. 以通知 extras 注入为主，封装为独立的岛参数构建器

新增 `XiaomiSuperIslandParams`（纯函数，负责 JSON 与 Bundle 组装）与 `XiaomiSuperIslandSupport`（能力探测）。两处通知构建末尾调用同一个 `XiaomiSuperIsland.attach(context, notification, content)`，由它判断能力并把 `miui.focus.param`、`miui.focus.pics` 写入 `notification.extras`。

理由：官方唯一公开的客户端接入路径就是 extras；集中到一个入口可以避免两处通知的写法漂移，也便于测试。备选方案是直接使用小米推送 SDK 或反射调用 SystemUI 私有接口，前者引入外部依赖且本应用不需要推送通道，后者属于非稳定 API，均放弃。

### 2. 能力探测只采用官方两条稳定判据，并做进程内缓存

判定必须同时满足：

- `Settings.System.getInt(resolver, "notification_focus_protocol", 0) >= 3`（只有 OS3 支持岛）。
- `ContentResolver.call(content://miui.statusbar.notification.public, "canShowFocus", null, Bundle{package})` 返回 `canShowFocus = true`。

不采用 `persist.sys.feature.island` 的反射读取：协议版本已经足以表达 OS3 能力，反射系统属性在非小米设备上无收益且可能被 ROM 改动。探测结果在进程内以 `Lazy` 缓存，避免每次更新通知都跨进程调用；系统权限或版本在进程生命周期内变化的场景不纳入考虑，服务重启后会重新探测。任何异常一律视为不支持。

替代方案是每次构建通知都实时探测，代价是常驻提醒每次轮换都会多一次 Binder 调用，且 `canShowFocus` 官方注明是耗时操作，因此放弃。

### 3. 岛参数只使用「图文模板」的一个大岛区域，图片用应用图标

`param_v2` 采用 `islandProperty = 1`（信息展示为主），`bigIslandArea.imageTextInfoLeft` 的 `textInfo` 承载文案：

- `frontTitle`：提醒时间（`HH:mm`，跨天时带「明日」前缀，与通知标题一致）。
- `title`：会话标题。
- `content`：提醒内容。
- `useHighLight = false`。

图片通过 `miui.focus.pics` 传入一个 `Icon.createWithResource(context, R.mipmap.ic_launcher)`，键名用固定常量；不新增图片资源，也不使用 `shareData` / `hintInfo` / `extraInfo`。

理由：模板自由度很高，但本项目只需要「一条提醒说了什么」，图文模板最小可用且不会因缺字段被系统丢弃。备选方案是逐模板挑选更贴近的样式（如倒计时模板），会引入与小米模板版本耦合的风险，而模板字段随 HyperOS 版本演进，收益不足以抵消维护成本。

### 4. 常驻提醒：首次摘要态、更新不展开、长时驻留

常驻提醒的 `param_v2` 取：

- `islandFirstFloat = false`（首次以摘要态出现，不打扰用户）。
- `enableFloat = false`（轮换或刷新更新时不自动展开）。
- `updatable = true`（持续性通知）。
- `filterWhenNoPermission = false`（权限被关闭时退化为普通通知而不是被过滤）。
- `param_island.dismissIsland = false` 且 `islandTimeout` 设为 12 小时，覆盖跨夜驻留；通知本身仍是 `ongoing`，真实生命周期由 `ReminderLockScreenService` 控制。

每次通知更新都重新写入完整岛参数，因此熄屏轮换、亮屏刷新、跨天去掉「明日」标识都会同步到岛，无需额外同步通道。备选方案是只在首次附加、后续仅更新通知文本，但系统会把岛内容当作一次性快照，导致岛停留在旧提醒上，放弃。

### 5. 到点提醒：首次自动展开一次，其余沿用默认行为

到点提醒的 `param_v2` 取 `islandFirstFloat = true`、`enableFloat = true`、`updatable = false`，不设置 `islandTimeout`，交由系统默认时长收起；通知本身仍 `autoCancel`，声音、震动、FullScreenIntent 全部保持现状。`baseInfo.title` 用会话标题、`content` 用通知正文（与 `notificationBody()` 相同的降级文案）。

理由：到点提醒的价值在「响一下并被看到」，自动展开一次与既有全屏提醒意图一致；不设置超时可以让系统按自身节奏收起，避免应用低估用户阅读时间。备选方案是设置极短 `islandTimeout` 追求不打扰，但会让展开一闪而过，放弃。

### 6. 静音与权限语义完全复用现有通知配置

岛参数只增加 extras，不修改渠道、重要性、声音、震动、`setSilent(true)` 或通知可见性。常驻提醒的静默由既有 `reminder_lockscreen_v2` 渠道加 `setSilent(true)` 保证，本次不引入任何会改变发声行为的字段（官方 `baseInfo.type`、`hintInfo` 等均与声音无关）。

## Risks / Trade-offs

- [岛参数属于小米私有 extras，HyperOS 版本演进可能改变字段含义] → 只用最小字段集；参数缺失或无法识别时系统退化为普通通知，提醒可达性不受影响；真机验证覆盖摘要态、展开态与到点展开。
- [`canShowFocus` 是跨进程耗时调用] → 进程内缓存探测结果，只在通知构建的附加步骤使用。
- [常驻提醒每 2 秒熄屏推进都更新通知，可能造成岛频繁重绘] → 只有内容真正变化时才 `notify`（既有逻辑已按当前提醒变化才重建）；岛侧 `updatable = true`，更新不展开。
- [到点提醒自动展开可能与用户正在进行的前台操作冲突] → 与既有全屏提醒行为一致，属于用户为提醒主动开启的能力；不额外叠加岛上的动作按钮。
- [非小米设备写入未知 extras 无效果但有极小解析风险] → 先探测再附加，非小米设备不会进入附加分支。
- [模拟器与非 HyperOS 3 真机无法验证岛的实际渲染] → 单元测试覆盖参数构建与探测降级分支，岛的视觉与展开行为记录为真机人工验证项。

## Migration Plan

1. 新增岛参数构建器与能力探测，先以单元测试覆盖 JSON 结构、静音字段与不支持时的降级。
2. 在 `ReminderLockScreenNotifications.build()` 中接入：附加参数后 `show()` 与轮换路径不变。
3. 在 `ReminderNotifications.show()` 中接入：附加参数后再 `notify`，其余行为不动。
4. 运行 `gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug`，在非小米模拟器上确认通知照常展示。
5. 在 HyperOS 3 小米/红米真机确认：摘要态、展开态、熄屏轮换同步、到点自动展开、权限关闭后降级。

回滚：删除两处附加调用即可恢复原状，无数据迁移与渠道变更，因此不需要版本迁移脚本。
