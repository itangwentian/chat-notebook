# Tasks

## 1. 岛参数构建与能力探测

- [x] 1.1 新增 `XiaomiSuperIslandParams`：用 Kotlin Serialization 生成 `param_v2` JSON（常驻与到点两种入参），并组装 `miui.focus.param` / `miui.focus.pics` 的 extras；验证：新增单元测试断言常驻参数含 `islandFirstFloat=false`、`enableFloat=false`、`updatable=true`、`dismissIsland=false`、12 小时 `islandTimeout`，到点参数含 `islandFirstFloat=true`、`enableFloat=true`、`updatable=false` 且不含 `islandTimeout`。
- [x] 1.2 单元测试覆盖文案转义：提醒内容含引号、换行、中文与 emoji 时生成的 JSON 可被 `Json.parseToJsonElement` 重新解析且字段值一致；验证：`gradlew.bat :app:testDebugUnitTest --tests "*XiaomiSuperIslandParamsTest*"` 通过。
- [x] 1.3 新增 `XiaomiSuperIslandSupport` 能力探测：读取 `Settings.System` 的 `notification_focus_protocol`、通过 `ContentResolver.call` 查询 `canShowFocus`，两者同时满足才返回可用，异常与读取失败一律视为不可用；验证：单元测试用假 Resolver/System 设置覆盖「协议为 3 且授权」「协议为 2」「协议读取失败」「授权查询抛异常」四种结果。
- [x] 1.4 新增 `XiaomiSuperIsland.attach()` 统一入口：能力不可用时直接返回原通知，可用时把 extras 写入通知并保持其他字段不变；验证：单元测试断言不可用分支下 `notification.extras.getString("miui.focus.param")` 为空，可用分支下非空且渠道、优先级、声音、震动相关字段未改变。

## 2. 常驻锁屏提醒上岛

- [x] 2.1 在 `ReminderLockScreenNotifications.build()` 末尾接入 `XiaomiSuperIsland.attach()`，使用当前轮换提醒的时间、会话标题与内容，并保持 `setSilent(true)`、`ongoing`、通知 id 与 PendingIntent 不变；验证：扩展 `ReminderLockScreenNotificationsTest`，断言可用时通知 extras 含岛参数且 `FLAG_ONLY_ALERT_ONCE` 仍在、通知无声音与震动，不可用时 extras 不含岛参数。
- [x] 2.2 确认更新路径复用同一构建逻辑：`ReminderLockScreenService` 的轮换、亮屏刷新、跨天与占位通知都不需要新增同步代码，占位通知不附加岛参数；验证：`gradlew.bat :app:compileDebugKotlin` 通过，并人工检查服务更新路径仍只调用 `ReminderLockScreenNotifications.show()`。
- [x] 2.3 更新常驻提醒相关的现有测试以适配新增 extras，确认静音与跨天文案断言仍成立；验证：`gradlew.bat :app:testDebugUnitTest --tests "*ReminderLockScreen*"` 通过。

## 3. 到点提醒上岛

- [x] 3.1 在 `ReminderNotifications.show()` 中先 `build()` 再接入 `XiaomiSuperIsland.attach()`（到点参数：首次自动展开、`updatable=false`），随后 `notify`；声音、震动、FullScreenIntent、通知 id 与 `wakeScreen()` 均不改动；验证：`gradlew.bat :app:compileDebugKotlin` 通过，新增单元测试断言可用时到点通知 extras 含岛参数，不可用时不含，且两种情况下通知重要性、渠道与 FullScreenIntent 一致。
- [x] 3.2 复用 `notificationBody()` 作为岛内容正文，确认默认提醒文案仍按当前语言降级；验证：`gradlew.bat :app:testDebugUnitTest --tests "*ReminderNotification*"` 通过。

## 4. 集成验证

- [x] 4.1 运行 `gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`，确认构建、单元测试与 lint 全部通过且无新增警告。
- [x] 4.2 在非小米模拟器上安装运行，确认常驻锁屏提醒与到点提醒的通知展示、静音、声音震动与改动前一致，且未因附加逻辑崩溃；验证：`adb install -r` 后观察到点提醒正常响铃并出现在通知栏，常驻提醒静默显示。
- [ ] 4.3 在 HyperOS 3 小米/红米真机上人工验证并记录结果：常驻提醒摘要态与展开态内容、熄屏轮换与亮屏刷新同步、跨天去掉「明日」标识、到点提醒自动展开一次、关闭系统焦点通知权限后降级为普通通知；无法在真机验证时在完成记录中如实注明。

## Workflow follow-up

- 本变更已随 1.5.10 发布（r60）。
- 4.3 完成真机验证后运行 `openspec validate xiaomi-super-island --strict` 并归档本变更。

## 验证记录

- 2026-12-16：`gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 全部通过，lint 报告无本次新增文件的告警。
- 新增单元测试覆盖：常驻与到点两套岛参数结构、引号/换行/中文/emoji 转义、能力探测四种分支、两处通知接线与静音字段不变。
- 模拟器 `emulator-5554`（API 35，非小米设备）实测：设置两条提醒后常驻锁屏通知以 `reminder_lockscreen_v2` 渠道发出，`sound=null`、`vibrate=null`、`flags=ONGOING_EVENT|ONLY_ALERT_ONCE|NO_CLEAR|FOREGROUND_SERVICE`，标题为「14:35 · 🤪草稿」、正文为当前轮换提醒；把系统时间前移后到点提醒按 `reminders_v3` 渠道（importance 4，渠道保留声音与 `[0,500,250,500]` 震动）发出，`flags=AUTO_CANCEL|HIGH_PRIORITY`、标题与正文正确。
- 上述两类通知的 extras 中都没有 `miui.focus.param` / `miui.focus.pics`，即非小米设备上零副作用；期间 `logcat -b crash` 为空，未崩溃。模拟器耳机静音，未用耳朵确认提示音，声音与震动以渠道配置未变为依据。
- 4.3 需要在 HyperOS 3 小米/红米真机上确认岛的实际渲染与展开行为，当前无法验证。
