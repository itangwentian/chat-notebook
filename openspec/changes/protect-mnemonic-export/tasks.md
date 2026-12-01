# Tasks

## 1. 依赖与 Activity 基础

- [x] 1.1 在 `app/build.gradle.kts` 添加 `androidx.biometric:biometric:1.1.0`，验证 `gradlew.bat :app:assembleDebug` 构建通过
- [x] 1.2 将 `MainActivity` 基类由 `ComponentActivity` 改为 `FragmentActivity`，验证 Compose 内容、ActivityResult 与现有界面单测仍通过

## 2. 设备认证网关

- [x] 2.1 新增 `DeviceAuthGate` 接口与 `Success` / `Cancelled` / `Unavailable` / `Failed` 结果类型，验证结果类型单元测试覆盖各分支语义
- [x] 2.2 实现 Android 侧认证：API 30+ 使用 `BIOMETRIC_WEAK or DEVICE_CREDENTIAL`；API 26–29 使用生物识别并以 `KeyguardManager` 锁屏确认作为降级；无锁屏返回 `Unavailable`，验证能力选择函数单元测试覆盖有/无生物识别、有/无锁屏的组合
- [x] 2.3 为认证结果映射添加单元测试（取消、锁定、错误码、无硬件、无录入），验证 `gradlew.bat :app:testDebugUnitTest --tests "*DeviceAuth*"` 通过

## 3. 接入查看助记词流程

- [x] 3.1 `CloudSyncPanel` 的「查看助记词」改为先调用认证网关，仅在 `Success` 后调用 `viewMnemonic()`；旧身份直接显示既有说明且不发起验证，验证 Compose 测试注入假网关后断言验证前界面无任何助记词
- [x] 3.2 关闭对话框、离开设置页或 Activity 重建时清除界面持有的助记词，验证 Compose 测试再次进入不显示明文
- [x] 3.3 为取消、验证失败、无锁屏、系统不可用分别提供可操作提示，验证 Compose 测试断言提示出现且助记词保持隐藏

## 4. 文档与端到端验证

- [x] 4.1 更新 README 的助记词与隐私说明，写明查看前需要系统验证及「界面门禁不抵抗 root/调试」的安全边界，验证对应段落存在且与实现一致
- [ ] 4.2 真机手测矩阵：指纹、人脸、锁屏密码、取消、连续失败锁定、未设置锁屏、旧身份、Activity 重建，验证结果记录在本变更 tasks.md 的验证记录中
- [x] 4.3 运行 `gradlew.bat :app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleRelease`，验证全部通过

## 5. 删除云端账户前的验证

- [x] 5.1 `CloudSyncPanel` 删除云端账户前调用认证网关，仅在 `Success` 后执行删除；取消静默中止，不可用与失败展示原因，验证假网关单元测试覆盖四种结果
- [x] 5.2 确认验证成功前不调用 `deleteAccount()`、不清除本机身份与登录状态，验证 Compose 或网关测试覆盖取消与失败分支

## 验证记录

- 2026-12-01：`gradlew.bat :app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleRelease` 全部通过；新增 `DeviceAuthGateTest` 与 `CloudSyncSettingsTest` 门禁用例全部通过。
- 2026-12-01：修复切换 `FragmentActivity` 后引入的请求码冲突：fragment 1.2.5 限制请求码只能占低 16 位，而 `androidx.activity` 的 launcher 使用 32 位随机码，导致转发等所有 ActivityResult 入口崩溃。显式升级 `androidx.fragment:fragment:1.8.6` 后编译、单测与 Lint 通过；通知权限、精确闹钟、目录选择、导出、转发、保存图片、图片多选、录音权限与锁屏验证兜底仍需真机回归。
- 尚未完成：任务 4.2 真机手测矩阵。当前环境未连接 Android 设备，指纹、人脸、锁屏密码、锁定、取消、无锁屏、旧身份与 Activity 重建需要在真机上补测。

## Workflow follow-up

- 评审通过并完成真机手测后，使用 `openspec-archive-change` 归档本变更。
