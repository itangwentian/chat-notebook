# Tasks

## 1. 窗口筛选、轮换与开关存储

- [x] 1.1 在 `reminder` 包新增纯函数 `windowPendingReminders()`、`nextReminderId()`、`replacementReminderId()`、`isNextDay()`、`nextSyncAt()`，常量 `LOCK_SCREEN_WINDOW_MS = 3 * 60 * 60 * 1000L`，并把锁屏展示计划抽成可测试的 `lockScreenPlan()`（开始 / 停止 / 停止并安排唤醒）。`windowPendingReminders()` 必须以当前 `ZoneId` 现算 `now < triggerAt <= max(nextDayStart, now + 3h)`：当天较晚的提醒不受 3 小时限制、23:55 能看到次日 00:01、次日 04:00 与次日 09:00 不提前展示、`triggerAt == now + 3h` 在内而 `+3h+1ms` 在外、已过点提醒一律排除、夏令时 23/25 小时的一天不漏不多。用固定时区 `Asia/Shanghai` 与一个夏令时时区覆盖上述窗口边界、零点前后 1 秒、`isNextDay()` 判定、单条与多条轮换、跨天后仍留在窗口的条目保持位置、失效替换，以及 `nextSyncAt()` 取「下一次本地零点 + 3 秒」与「最早窗口外提醒的 `triggerAt - 3h`」中较早者、已过期回落到 `now + 1s`、无未来提醒时返回空；验证命令 `gradlew.bat :app:testDebugUnitTest --tests "com.chatnotebook.app.reminder.ReminderLockScreenLogicTest"`。
- [x] 1.2 新增 `ReminderLockScreenSettings`（SharedPreferences，`enabled` 默认 `true`，保留 `last_shown_reminder_id`），提供读取、写入与清除轮换位置的方法；读取到的 id 是否沿用由调用方按“是否仍在窗口内”判断，不做自然日重置；用 Robolectric 测试默认开启、关闭后持久化、重新读取仍为关闭，以及窗口为空时返回空 id；验证命令 `gradlew.bat :app:testDebugUnitTest --tests "com.chatnotebook.app.reminder.ReminderLockScreenSettingsTest"`。

## 2. 常驻通知与前台服务

- [x] 2.1 新增 `ReminderLockScreenNotifications`：创建独立渠道 `reminder_lockscreen_v2`（`IMPORTANCE_DEFAULT` 但显式无声音、无震动、无角标、`VISIBILITY_PUBLIC`；实测 `IMPORTANCE_LOW` 的静默通知在 Android 15 锁屏不渲染），构建常驻通知（标题为 `HH:mm · 会话标题`、非当天时用 `reminder_lockscreen_time_tomorrow` 前缀、正文为提醒内容、多条时显示位置、固定通知 id、点击 Intent 带会话与消息 extra，不设置全屏意图）；Robolectric 测试校验渠道与通知字段、次日提醒带“明日”前缀、权限关闭时不发布、点击 extra 可被 `ReminderNotifications.consumeRoute()` 读取；验证命令 `gradlew.bat :app:testDebugUnitTest --tests "com.chatnotebook.app.reminder.ReminderLockScreenNotificationsTest"`。
- [x] 2.2 在 `AndroidManifest.xml` 增加 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE` 权限，声明 `android:foregroundServiceType="specialUse"` 的服务与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`，新增窗口唤醒广播接收器（`exported=false`）；验证 `gradlew.bat :app:assembleDebug` 构建通过且 `gradlew.bat :app:lintDebug` 不新增清单相关错误。
- [x] 2.3 实现 `ReminderLockScreenService`：`onStartCommand` 立即 `startForeground`（使用传入首条提醒或占位文案），收集 `scheduledReminders()` 并按当前时间算窗口；注册亮屏、熄屏、日期、时间、时区广播，熄屏推进轮换、亮屏与系统变化重算窗口、数据变化时保持或替换当前提醒。所有刷新路径都用当前时间重算：当前提醒仍在窗口内就保持（仅更新“明日”标识），不在则用 `replacementReminderId()` 替换，窗口为空时 `stopForeground(STOP_FOREGROUND_REMOVE)` 并 `stopSelf()`；返回 `START_STICKY` 并在重建时按当前时间恢复；验证 `gradlew.bat :app:assembleDebug` 通过，并用 Robolectric 服务测试或可注入时钟的逻辑测试覆盖“窗口为空自动停止”“熄屏推进下一条”“跨天后保留窗口内条目只改标识”与“次日凌晨提醒在 23:55 已展示”。
- [x] 2.4 实现 `ReminderLockScreenController.sync()` 与窗口唤醒闹钟：按开关、隐私同意、通知权限与渠道、记录目录、窗口与未来提醒数量决定启动、停止或安排闹钟；用 `nextSyncAt()` 的结果注册一次性闹钟（固定 `requestCode`、每次先 `cancel` 再 `set`、目标不晚于 `now + 1s` 时回落到 `now + 1s`），两者都不存在时才取消；闹钟使用 `setExactAndAllowWhileIdle()`，无精确权限时降级 `setAndAllowWhileIdle()`，由广播接收器恢复目录后再次 `sync()`；验证 `lockScreenPlan()` 与 `nextSyncAt()` 单元测试覆盖四类分支、“次日 09:00 的提醒在 06:00 被唤起”与零点边界，并在模拟器用 `adb shell dumpsys alarm` 确认闹钟注册、覆盖与取消。

## 3. 触发入口与设置界面

- [x] 3.1 在 `MainActivity.onStart`、记录目录就绪与 `scheduledReminders` 变化时调用 `sync()`；在 `ReminderReceiver` 触发提醒后、`ReminderRescheduleReceiver` 重排后补充 `sync()`；验证：应用内新建一条当天提醒后通知栏出现常驻提醒，新建一条次日 3 小时内的提醒后也立即出现并标注“明日”，取消后消失。
- [x] 3.2 在 `SettingsScreen` 存储分区与关于分区之间新增「锁屏提醒」卡片（标题、说明、Material 3 `Switch`、`testTag`），说明文案写明“今日与未来 3 小时”，切换时写入偏好并立即 `sync()`；开启时若通知权限或渠道不可用，用 Toast 提示。为 `values`、`values-zh`、`values-ja` 增加渠道名称与描述、分区标题与说明、通知标题格式、`reminder_lockscreen_time_tomorrow`、位置指示、占位文案与权限提示；验证 `gradlew.bat :app:testDebugUnitTest --tests "com.chatnotebook.app.StringResourceConsistencyTest"` 与 `--tests "com.chatnotebook.app.ui.SettingsScreenTest"`，并在模拟器确认开关默认开启、关闭后常驻通知立即消失。

## 4. 集成验证

- [x] 4.1 运行 `gradlew.bat :app:assembleDebug`、`gradlew.bat :app:testDebugUnitTest`、`gradlew.bat :app:lintDebug`，记录全部结果与未通过项；确认 `server/` 未参与构建。结果：三条命令均通过（含修复协程取消误判后的一次全量重跑），`server/` 未参与构建。
- [ ] 4.2 在模拟器验证锁屏行为：设置今天 3 条提醒后熄屏再点亮，连续三次分别看到不同提醒；取消当前展示的提醒后锁屏切换；一条提醒到点后常驻展示刷新且到点通知仍发声；关闭开关后常驻通知消失、重新开启后恢复；重启设备后窗口内提醒恢复展示；关闭通知权限时不出现常驻提醒。
- [ ] 4.3 在模拟器验证跨天与窗口：把系统时间调到 23:55，构造当天无提醒、次日 00:01 有提醒的情况，确认零点前就展示并标注“明日”；跨过零点后确认“明日”标识消失且到点后该条移除。再构造次日 09:00 的提醒，把时间调到 20:00 确认不展示，调到 06:00 后确认自动出现（无需打开应用）。
- [ ] 4.4 在模拟器验证时区与时间变化：修改系统时区后确认按新时区的当天与 3 小时窗口重新筛选；把系统时间调回前一天后确认已触发/已取消的提醒不会复活。如实记录无法验证的项（例如设备关机跨天需真机重启）。

### 设备验证记录（Android 15 模拟器，adb）

已验证：

- 锁屏渲染：常驻通知出现在锁屏，标题 `HH:mm · 会话标题`，正文为提醒内容。
- 轮换：窗口内两条提醒时位置指示为 `1 / 2`；熄屏再点亮推进到 `2 / 2`，再次熄屏/点亮回绕到 `1 / 2`。
- 开关：设置页关闭「锁屏提醒」后偏好为 `false`、服务退出前台、通知 `19539` 消失；重新开启后服务与通知恢复。
- 取消当前展示的提醒：在会话提醒列表取消窗口内唯一提醒后，常驻通知 `19539` 消失、服务停止，`dumpsys alarm` 中窗口唤醒闹钟被取消并回落到「下一个本地零点 + 3 秒」。
- 跨天：时钟 23:50 时 2026-12-16 00:50 的提醒显示为 `Tomorrow 00:50 · 读书笔记`；时钟走到 00:05 后通知保留、位置不变，标题变为 `00:50 · 读书笔记`。
- 自动唤醒：时钟 21:49:50、00:50 提醒距窗口起点 10 秒时窗口为空、服务停止，`dumpsys alarm` 显示 `REMINDER_LOCK_SCREEN_SYNC` `origWhen=2026-12-15 21:50:00 window=0 exactAllowReason=permission`；约 15 秒后通知与服务自动恢复，无需打开应用。
- 点击跳转：通知的 `EXTRA_SESSION_ID`/`EXTRA_MESSAGE_ID` 由单测覆盖，设备上点击后进入对应会话。

未验证（如实记录）：

- 4.2：锁屏渲染、轮换、开关、取消后切换、跨天与自动唤醒已验证；「到点后常驻展示刷新」「重启设备后恢复」「关闭通知权限后不出现常驻提醒」三项未在设备上验证。到点通知（渠道 `reminders_v3`）确认正常发出，但未在同一时刻确认常驻展示已切换到下一条。
- 4.3：23:50 → 00:05 的跨天展示与「明日」标识消失已验证；「23:55 时次日 00:01 的提醒已展示」「次日 09:00 的提醒在 20:00 不展示、06:00 无打开应用自动出现」两项未验证。
- 4.4：修改系统时区后重新筛选、把系统时间回拨后已触发/已取消提醒不复活，两项均未验证。
- 重启设备后恢复展示：模拟器 `reboot` 后 adb 长时间停留在 `offline`，未能取得开机后的通知与服务状态，该路径仅有 `ReminderRescheduleReceiver` 的 `BOOT_COMPLETED` 与 `sync()` 代码保障。
- 关闭通知权限时不出现常驻提醒：仅由 `ReminderLockScreenNotificationsTest` 覆盖，未在设备上关闭权限实测。
- 验证期间为构造 23:55/00:05 场景把模拟器时钟改到了 2026-12-15 21:50 前后，并关闭了「自动设置时间」。后续复查时 `emulator-5554` 已恢复 `device` 在线且 `auto_time=1`，时钟与主机 UTC 一致；模拟器系统时区仍为 `GMT`（主机为 `Asia/Shanghai`），继续做 4.4 时区验证前需先在模拟器上切回 `Asia/Shanghai`。

## Workflow follow-up

- 本变更已随 1.5.9 发布（r59），1.5.10 保留原有行为。
- 剩余 4.2–4.4 的设备核对完成后运行 `openspec validate lockscreen-today-reminders --strict` 并归档该变更。
