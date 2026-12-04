# Tasks

## 1. 启动检查

- [x] 1.1 在 `update/AppUpdate.kt` 新增 `UpdateCheck` 共享状态，保证每次应用启动只检查一次，验证方式：`Mutex` 加 `checked` 守卫，并发调用复用同一结果
- [x] 1.2 `MainActivity` 进入主界面时触发检查并收集结果，验证方式：`LaunchedEffect(Unit)` 只执行一次，重复进入由 `checked` 守卫跳过

## 2. 侧边栏提示

- [x] 2.1 有新版本时侧边栏设置齿轮使用错误色（红色），验证方式：`ChatScreen` 按 `hasUpdate` 切换 `colorScheme.error`
- [x] 2.2 在“设置”文字右下角显示小号“有新版本”标记，无新版本时不显示，验证方式：`ChatScreenTest` 断言标记显隐
- [x] 2.3 设置页更新面板优先复用启动检查结果，验证方式：`UpdatePanel` 先读 `UpdateCheck.available`，为空时回退到原有检查

## 3. 验证

- [x] 3.1 运行 `.\gradlew.bat :app:testDebugUnitTest`、`.\gradlew.bat :app:assembleDebug`、`.\gradlew.bat :app:lintDebug`
- [x] 3.2 运行 `npx --yes @fission-ai/openspec@2.0.0 validate --all --strict`
- [x] 3.3 在模拟器冷启动并打开侧边栏，确认存在新版本时齿轮为红色且显示“有新版本”，无新版本时保持原样（已用 release 包验证两种状态，临时降版本触发更新提示后已恢复正式版本号）

## Workflow follow-up

- 变更验收后按项目约定归档到 `openspec/changes/archive/`。