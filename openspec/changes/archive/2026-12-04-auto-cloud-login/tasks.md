# Tasks

## 1. 自动登录

- [x] 1.1 `CloudSyncManager` 在授权请求缺失令牌或刷新失效时用本机身份重新登录并重试，复用登录互斥锁；验证方式：单测覆盖缺失令牌、刷新被拒绝与抑制自动登录
- [x] 1.2 `CloudSyncScheduler` 放宽 `canRun` 的令牌前置条件，增加手动退出登录的进程内抑制标记并在重新登录、创建或导入身份时清除；验证方式：编译与现有同步用例通过
- [x] 1.3 `CloudSyncPanel` 随同步状态更新登录态展示；验证方式：编译通过，界面人工复核归入 2.3

## 2. 测试与验证

- [x] 2.1 更新 `CloudSyncManagerTest` 中清除令牌与刷新被拒绝的既有断言，并新增自动登录、手动退出抑制用例；验证方式：`.\gradlew.bat :app:testDebugUnitTest` 通过
- [x] 2.2 运行 `.\gradlew.bat :app:lintDebug` 与 `openspec validate auto-cloud-login --strict`
- [ ] 2.3 在模拟器或真机确认：已保存身份但无令牌时打开应用会自动登录并同步；令牌失效后自动恢复；主动退出登录后本次进程内保持未登录，重启应用恢复自动登录

## Workflow follow-up

- 变更验收后按项目约定归档到 `openspec/changes/archive/`。