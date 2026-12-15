# Design

## Context

动机见 `proposal.md`，行为契约见 `specs/lock-screen-reminders/spec.md`。

当前实现的关键约束：

- 提醒以 `ReminderRecord` 存放在对话记录文件中，由 Room 生成可重建索引；`PersistentChatRepository.scheduledReminders()` 已提供全部待触发提醒的 `Flow<List<ReminderPreview>>`，包含提醒 id、会话、消息 id、触发时间、单行文本与会话标题。
- `ReminderPreview.text` 已按“消息正文优先、为空退化为会话标题”的规则裁剪，可直接作为锁屏展示正文。
- 到点提醒由 `AlarmManager` 的一次性闹钟触发 `ReminderReceiver`，通知点击通过 `ReminderNotifications.EXTRA_SESSION_ID` / `EXTRA_MESSAGE_ID` 交给 `MainActivity` 跳转并高亮消息，锁屏展示复用同一条跳转路径。
- `minSdk = 26`、`targetSdk = 35`，未引入 WorkManager 与推送 SDK；数据层与同步协议不感知本次展示功能。
- `MainActivity.onStart` 已负责在同意隐私政策后重排提醒；`ReminderRescheduleReceiver` 处理开机与系统时间、时区变化。
- 单 Activity + Compose；设置页由 `SettingsScreen` 组合各个分区。

## Goals / Non-Goals

**Goals:**

- 锁屏与通知栏展示“当天剩余待触发提醒 ∪ 未来 3 小时提醒”，内容含触发时间与消息正文，跨天提醒带“明日”标识。
- 多条窗口内提醒在每次点亮屏幕时按时间顺序轮换，且内容始终与当前提醒数据一致。
- 跨过本地零点后自动重算窗口并去掉“明日”标识，仍在窗口内的提醒保持展示位置；窗口外的最早提醒进入 3 小时窗口时自动开始展示，均不依赖用户重新打开应用。
- 不改变提醒记录、快照格式、Room 索引与同步协议。
- 系统通知不可用、用户关闭开关或窗口为空时不留下常驻通知与后台开销。

**Non-Goals:**

- 不实现真正的锁屏控件或锁屏全屏页面；Android 10+ 对后台弹界面限制严格，非系统应用无法稳定做到。
- 不覆盖 3 小时窗口之外的提醒预告：次日白天的提醒不会提前出现在锁屏上，只有进入窗口后才展示。
- 不新增提醒的重复规则、贪睡或自定义铃声。
- 不保证被系统“强制停止”后仍能运行，这是 Android 平台限制。
- 不做厂商 ROM 自启动适配，仅在必要时沿用现有后台限制提示。

## Decisions

### 1. 展示载体：无声常驻通知 + `specialUse` 前台服务

锁屏展示使用固定 id 的常驻通知，由一个前台服务持有并更新：

- 通知渠道 `reminder_lockscreen_v2` 使用 `IMPORTANCE_DEFAULT` 但显式 `setSound(null, null)`、`enableVibration(false)`、`setShowBadge(false)`、`lockscreenVisibility = PUBLIC`，与到点的 `reminders_v3` 高优先级渠道完全分开。实测 Android 15 上 `IMPORTANCE_LOW` 的静默通知不会渲染到锁屏（通知栏可见，但归入 Silent 分组），所以改用默认重要性并显式清空声音与震动：既能出现在锁屏，又不发声、不震动。
- 通知设置 `setOngoing(true)`、`setAutoCancel(false)`、`setOnlyAlertOnce(true)`、`setShowWhen(false)`，不设置全屏意图，不主动点亮屏幕；若系统把渠道重要性改为静音，仍按系统设置执行。
- 前台服务声明 `android:foregroundServiceType="specialUse"` 并声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE` 权限；Android 14+ 在清单里补充 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明用途。服务用两参 `startForeground()` 让系统按清单类型注册，通知通过 `NotificationManager.notify()` 以同一 id 更新。
- 服务启动后立即 `startForeground`（先用传入的首条提醒构建通知，取不到时用“正在更新今日提醒”占位），满足 5 秒内必须展示通知的要求，随后用 Room 流替换为真实内容。

替代方案：锁屏控件。Android 5.0 起第三方锁屏控件被移除，仅部分平板版本与厂商 ROM 支持，无法作为通用实现。替代方案：每次亮屏启动全屏 Activity 覆盖锁屏。需要后台启动 Activity，Android 10+ 默认拦截，且误触与隐私风险高。替代方案：只发一条普通通知。无法监听亮屏完成轮换，且用户可滑除。以上均放弃。

### 2. 数据与展示窗口：只读现有提醒流

锁屏展示不新增存储字段，直接消费 `scheduledReminders()`：

- `scheduledReminders()` 已只包含 `scheduled` 状态、会话未删除的提醒，并按触发时间排序；展示层再过滤 `triggerAt > now`，保证不会展示已过点但尚未清理的记录。
- 展示窗口是“当天剩余待触发提醒”与“未来 3 小时”的并集，上界取 `max(nextDayStart, now + 3h)`；常量 `LOCK_SCREEN_WINDOW_MS = 3 * 60 * 60 * 1000L`。这样 23:55 时能看到次日 00:01 的提醒，同时不会把次日白天的提醒提前展示。
- 窗口筛选与轮换写成纯函数，接收 `List<ReminderPreview>`、当前时间与 `ZoneId`，便于单元测试：
  - `windowPendingReminders()`：按 `LocalDate.now(zone)` 取 `dayStart` 与 `nextDayStart`（`atStartOfDay(zone)` 逐日推进，夏令时 23/25 小时的一天也正确），保留 `now < triggerAt <= max(nextDayStart, now + 3h)` 的提醒，按 `triggerAt`、`id` 稳定排序。
  - `nextReminderId()`：在有序列表中取当前 id 的下一条，末尾回到第一条；当前 id 不在列表中时取第一条。
  - `replacementReminderId()`：当前展示的提醒失效时，取触发时间晚于失效提醒的第一条，没有则取第一条。
  - `isNextDay(triggerAt, now, zone)`：用于决定是否加“明日”标识，等价于 `triggerAt >= nextDayStart`。
- 边界显式定义：`triggerAt == dayStart` 属于当天；`triggerAt == nextDayStart` 属于次日，但仍在 3 小时窗口内，因此会以“明日”标识展示；`triggerAt == now + 3h` 恰好在内，`+3h+1ms` 才被排除；`triggerAt <= now` 一律排除。提醒自身到点由 `ReminderReceiver` 负责，锁屏展示不参与“是否该响”的判断。
- 轮换位置仍以 `last_shown_reminder_id` 存入开关同一份 SharedPreferences，但有效性判定改为“是否仍在当前窗口内”，不再按自然日重置：跨天后仍留在窗口里的提醒保持展示位置，只有离开窗口才按 `replacementReminderId()` 替换，避免零点刷新导致展示无故跳动。

### 3. 轮换时机：熄屏推进、亮屏刷新

服务动态注册 `ACTION_SCREEN_OFF`、`ACTION_SCREEN_ON`、`ACTION_DATE_CHANGED`、`ACTION_TIME_CHANGED`、`ACTION_TIMEZONE_CHANGED`：

- 收到 `ACTION_SCREEN_OFF` 时推进到下一条并立即更新通知。用户下一次点亮屏幕时，锁屏已经是要展示的新内容，避免先看到旧内容再跳变。
- 收到 `ACTION_SCREEN_ON` 时只按当前时间重新筛选并重发通知（处理跨天、时间变更、数据变动），不再推进，保证“每次点亮屏幕看到下一条”且不会同一次亮屏连续跳两条。
- 日期、时间、时区变化时重新筛选窗口；跨天后仍在窗口内的提醒保持展示位置，只把“明日”标识去掉，离开窗口的按替换规则处理。
- 每条刷新路径（熄屏、亮屏、数据流、日期/时间/时区广播、闹钟、服务重建）都用当前时间重算窗口：当前展示的提醒仍在窗口内则保持不变；不在窗口内则按 `replacementReminderId()` 选一条；窗口为空则移除通知并停止服务。熄屏推进前同样先重算窗口，避免推进到已经失效的条目。
- 刷新后窗口为空时立即 `stopForeground(STOP_FOREGROUND_REMOVE)` 并 `stopSelf()`，不允许保留上一条内容作为残留通知。

数据刷新来自两部分：服务内持续收集 `scheduledReminders()`；同时 `ReminderLockScreenController.sync()` 在应用启动、提醒保存/取消/触发、开机、时间变更、设置开关切换时被调用。数据刷新时若当前展示的提醒仍在列表内则保持不动，否则按 `replacementReminderId()` 切换，避免后台同步或消息编辑导致展示位置无故跳动。

### 4. 服务启停与窗口进入唤醒

`ReminderLockScreenController` 统一负责可见性与生命周期，`sync(context)` 的判定顺序：

1. 开关关闭、未同意隐私政策、通知权限或渠道不可用 → 停止服务、移除通知、取消唤醒闹钟，不弹提示。
2. 记录目录不可用 → 停止服务（数据无法读取，等下次目录就绪再同步）。
3. 窗口内存在待触发提醒 → 启动（或复用）前台服务。
4. 窗口内没有待触发提醒 → 停止服务并移除通知。

无论走哪条分支，最后都调用 `scheduleWakeUp()`。`nextSyncAt(reminders, now, zone)` 在以下时刻中取最早的一个，存在就注册一次唤醒闹钟，全部为空才取消：

- 窗口非空时：下一次本地零点 + 3 秒，用于去掉“明日”标识并重算窗口，避免零点刷新空档；
- 存在窗口外的最早提醒时：该提醒的 `triggerAt - 3h`，也就是它进入窗口的时刻，保证用户不打开应用也能按时看到提醒；
- 没有任何未来待触发提醒时：不注册。

结果不晚于 `now + 1s` 时改为 `now + 1s`，避免探测时间落在过去导致立即重复触发；夏令时当天零点不存在或被跳过时以 `atStartOfDay` 的结果为准。

唤醒闹钟的细节：

- 使用固定 `requestCode` 的同一个 `PendingIntent`，每次 `sync()` 先 `cancel` 再 `set`，重复调用不产生多条闹钟；广播接收器注册为 `exported=false`（`AlarmManager` 的显式 PendingIntent 不需要导出）。
- 通过 `setExactAndAllowWhileIdle()` 注册，缺少精确闹钟权限时降级为 `setAndAllowWhileIdle()`；降级且系统拦截后台启动时，靠服务内动态注册的 `ACTION_DATE_CHANGED` / `ACTION_TIME_CHANGED` / `ACTION_TIMEZONE_CHANGED` 与下一次 `ACTION_SCREEN_ON` 兜底，仍然失败则等应用下次打开或 `BOOT_COMPLETED` 恢复，不循环重试。
- 广播接收器恢复记录目录后再次调用 `sync()`；`BOOT_COMPLETED`、`TIME_SET`、`TIMEZONE_CHANGED` 的既有 `ReminderRescheduleReceiver` 在重排提醒后同样调用 `sync()`，保证关机跨天、改时间、改时区后按新的本地日期与窗口重算。

服务返回 `START_STICKY`：进程被系统回收后由系统重建，重建时先以占位通知 `startForeground`，再用当前时间重算窗口恢复内容；若此时开关已关闭或窗口为空则自行停止。窗口为空且无未来提醒时不保留服务，避免全天占用前台服务。

### 5. 通知内容与点击

- 标题：`HH:mm · 会话标题`；触发时间不在当天时前缀改用字符串资源 `reminder_lockscreen_time_tomorrow`（中文“明日 %1$s”、英文“Tomorrow %1$s”、日文“明日 %1$s”），避免用户把次日凌晨的提醒误读成当天。正文：`ReminderPreview.text`（消息正文或退化后的会话标题），使用 `BigTextStyle` 支持长文本，超出展示上限由现有预览裁剪规则处理。
- 窗口内提醒多于一条时，用 `subText` 显示“第 n 条 / 共 m 条”，让用户理解轮换位置；只有一条时不显示。
- 小图标沿用 `android.R.drawable.ic_popup_reminder`，与到点提醒保持一致，不新增图片资源。
- 点击使用 `PendingIntent.getActivity` 指向 `MainActivity`，附带既有 `EXTRA_SESSION_ID` / `EXTRA_MESSAGE_ID`；`MainActivity` 现有逻辑负责切换会话、定位与高亮消息，消息已删除时只打开会话。请求码使用固定常量，避免与到点提醒的通知 id 冲突。
- 通知 id 使用独立固定值，不能用 `reminderId.hashCode()`，否则会和到点通知互相覆盖。

### 6. 设置开关

- 新增 `ReminderLockScreenSettings`（SharedPreferences），键 `enabled` 默认 `true`；开关状态仅本机保存，不写入记录文件，不参与局域网或云端同步。
- 设置页在存储分区与关于分区之间新增“锁屏提醒”卡片：标题、说明文字与 Material 3 `Switch`；切换时写入偏好并立即调用 `sync()`。开启时若通知权限或渠道不可用，用 Toast 提示“通知已关闭，锁屏提醒无法显示”，但仍保存开关状态，权限恢复后自动生效。
- 关闭开关的服务停止顺序：`stopForeground(STOP_FOREGROUND_REMOVE)` → `stopSelf()` → 取消唤醒闹钟，确保通知立即消失。

### 7. 本地化与无障碍

- 新增文案全部进入 `values`、`values-zh`、`values-ja`：渠道名称与描述、分区标题与说明、通知标题格式、位置指示、占位与权限提示；保持三套资源键与占位参数一致，通过 `StringResourceConsistencyTest`。
- 开关使用整行可点击区域并带 `testTag`，说明文字同时作为无障碍描述；通知内容不依赖颜色或图标传达“这是提醒”。

### 8. 测试与验证

- 纯逻辑单测：3 小时窗口边界（`triggerAt == now + 3h` 在内、`+3h+1ms` 在外）、23:55 能看到次日 00:01、次日 09:00 在 20:00 时不展示而 06:00 时展示、当天较晚提醒不受 3 小时限制、零点前后 1 秒、次日零点归属与“明日”判定、夏令时 23/25 小时的一天、跨天后轮换保持、轮换顺序与回绕、失效后的替换选择、`nextSyncAt()` 取“零点 +3 秒”与“进入窗口时刻”中较早者（含已过期回落到 `now + 1s`）、时区变更后的重新筛选。
- Robolectric 通知测试：渠道为默认重要性且无声无震动、`VISIBILITY_PUBLIC`、`ongoing`、标题含时间与会话标题、次日提醒带“明日”前缀、正文取消息内容、点击 Intent 带会话与消息 extra、通知权限关闭时不发布。
- 设置测试：默认开启、关闭后持久化、重新读取仍为关闭。
- 模拟器验证：设置今日多条提醒后熄屏点亮轮换；取消当前提醒后展示变化；把系统时间调到 23:58 观察跨天切换；关闭开关后常驻通知消失；重启设备后恢复。

### 9. 跨天与 3 小时窗口核对表

| 场景 | 预期行为 |
| --- | --- |
| 23:55，当天无提醒，次日 00:01 有提醒 | 窗口上界为 02:55，立即展示并在标题标明“明日” |
| 23:55，当天无提醒，次日 04:00 有提醒 | 窗口上界仍是 02:55，不展示；次日 01:00 进入窗口后才展示 |
| 20:00，次日 09:00 有提醒 | 不存在当日提醒且不在 3 小时内，窗口为空；次日 06:00 由进入窗口闹钟唤起展示 |
| 09:00，当天 20:00 有提醒 | 当天剩余提醒不受 3 小时限制，立即参与轮换 |
| 23:59 的提醒在 23:59:30 已触发 | 状态变为 `fired`，刷新后从窗口移除；窗口仍非空则继续展示其他条目 |
| 23:59 的提醒未触发，00:01 才刷新 | `triggerAt` 已早于当前时间，超出窗口被剔除；超过 5 分钟宽限后由 `expirePastDueReminders()` 取消 |
| 次日 00:00:00 的提醒，当前 23:57 | 已在窗口内，展示为“明日 00:00”；跨过零点后只去掉“明日”标识 |
| 零点时设备熄屏、服务存活 | 00:00:03 的唤醒闹钟触发 `sync()`，重算窗口并刷新标识 |
| 零点时进程已被回收 | 唤醒闹钟同样拉起接收器；若降级闹钟被拦截，则由 `SCREEN_ON`、打开应用或开机广播纠正 |
| 关机跨天 | `BOOT_COMPLETED` → `ReminderRescheduleReceiver` 重排 → `sync()` 按当前时间重算窗口 |
| 时区从 UTC+8 改为 UTC-5 | 窗口每次用当前 `ZoneId` 现算，不缓存 dayStart；轮换按新窗口重排 |
| 系统时间调回昨天 | `fired`/`cancelled` 是终态不会被重置，过点的 `scheduled` 已被过期清理取消；只展示当前时间之后且在窗口内的提醒 |
| 提醒恰好等于 `now + 3h` | 属于窗口内，可以展示；再晚 1 毫秒即被排除 |
| 当天 23:59 创建次日 00:01 的提醒 | 立即进入窗口并展示为“明日 00:01”，不需要等到零点 |

## Risks / Trade-offs

- [前台服务被厂商省电策略或用户强行停止] → 无法彻底规避；应用重新打开、设备重启或精确闹钟触发时会恢复，设置页沿用现有“允许自启动、关闭电池优化”的提示，不承诺绝对存活。
- [Android 13+ 用户可滑除前台服务通知] → 服务继续运行，下一次亮屏或数据变化时会重新发布通知；不阻止用户操作。
- [用户关闭锁屏通知或降低渠道重要性] → 无法绕过系统策略，应用静默遵循；渠道或通知被关闭时停止服务，避免无意义占用。
- [亮屏瞬间锁屏仍显示上一帧] → 采用熄屏时推进、亮屏时重发，正常路径下已提前准备好下一条；极端时序下仍可能短暂显示旧内容，属系统绘制时序。
- [通知渠道创建后重要性、声音、震动不可修改] → 渠道 id 带版本号；若后续需要调整提示方式，只能换新渠道 id。
- [窗口进入与零点刷新依赖精确闹钟与后台启动权限] → 无精确闹钟权限时降级为不精确闹钟；再被后台启动限制拦截时，靠日期/时间/时区广播与下一次亮屏兜底，全部失效则等应用下次打开或开机，作为已知取舍写入验证记录。
- [零点到首次刷新之间可能仍带“明日”标识] → 零点唤醒闹钟设为 00:00:03，正常路径只会在数秒内可见旧标识；极端时序下用户可能在零点后极短时间点亮屏幕看到“明日”，下一次刷新即纠正，不为此强制点亮屏幕。
- [3 小时窗口长度是硬编码取舍] → 更短会让次日凌晨提醒来不及预告，更长会把次日白天提醒提前混入锁屏；当前固定 3 小时且不提供设置项，若后续需要调整只改一个常量。
- [`specialUse` 前台服务类型在应用商店上架时需要说明用途] → 当前通过 GitHub/Gitee 分发；若上架需补充声明，不影响功能实现。
- [同一提醒在多台设备各自展示] → 提醒本身按现有同步规则传播，各设备按本地时区独立判断“当天”，属预期行为。

## Migration Plan

- 无数据迁移：不修改快照、会话文件、Room 表结构与同步协议。
- 清单新增前台服务与两个普通权限；升级安装后由下一次应用启动、开机广播或提醒变化触发首次同步。
- 新增独立通知渠道，不影响既有 `reminders_v3` 渠道与到点通知。
- 回滚：移除服务与开关后常驻通知随进程停止消失，记录与提醒不受影响；已创建的锁屏渠道可由后续版本删除。
