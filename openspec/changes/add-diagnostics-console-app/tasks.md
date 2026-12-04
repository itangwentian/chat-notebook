# Tasks

## 1. 独立工程脚手架

- [ ] 1.1 新建 `server/diagnostics-android/`：`settings.gradle.kts`（pluginManagement 指向 google/mavenCentral、根项目 `diagnostics-console`）、`build.gradle.kts`（`com.android.application`、Kotlin、Compose 插件，namespace/applicationId `com.chatnotebook.diagnostics`，compileSdk/targetSdk 35、minSdk 26、Java 17）、`gradle.properties`（`android.useAndroidX=true`）；验证 `.\gradlew.bat -p server/diagnostics-android help` 成功且根工程 `settings.gradle.kts` 未被修改
- [ ] 1.2 添加 `AndroidManifest.xml`（单 Activity、`usesCleartextTraffic="false"`、应用名「维测工具」）、Material 3 主题、启动图标与字符串资源；验证 `.\gradlew.bat -p server/diagnostics-android assembleDebug` 产出 APK
- [ ] 1.3 声明依赖：Compose BOM 2025.10.00、activity-compose、material3、lifecycle-viewmodel-compose、coroutines-android、OkHttp、kotlinx-serialization-json；测试依赖 junit、coroutines-test、mockwebserver；验证 `assembleDebug` 可解析全部依赖

## 2. 数据层与凭据存储

- [ ] 2.1 实现诊断 DTO 与 JSON 解析（`generatedAt`、`accounts[].sessions[]`，字段可空，`ignoreUnknownKeys = true`）；新增解析测试，用 `server/test/diagnostics.test.ts` 中的响应结构作为样例，验证可完整反序列化
- [ ] 2.2 实现 `DiagnosticsRepository`：OkHttp 请求 `GET {baseUrl}/v1/admin/diagnostics`，携带 `X-Admin-Token` 与 `Accept: application/json`，超时连接 10 秒/读取 15 秒；将 401、404、其他非 2xx、`IOException` 映射为可区分错误；用 MockWebServer 覆盖 200/401/404/网络异常并通过单测
- [ ] 2.3 实现服务地址校验（去空白、必须 `https://`、去掉末尾 `/`）与配置读写：地址明文存私有 `SharedPreferences`，令牌用 Android Keystore AES/GCM 加密存储（复用主工程 `KeystoreCredentialStore` 的实现思路）；新增 URL 校验单测，验证非法地址被拒绝
- [ ] 2.4 实现配置状态：首次无配置、已保存配置（令牌留空沿用旧值）、清除配置三种状态；验证单测覆盖状态迁移，且日志与异常不输出令牌明文

## 3. 聚合口径与界面

- [ ] 3.1 实现 `DiagnosticsMetrics` 纯函数：账户总数、启用/停用数、在线会话（未吊销且 120 秒内）、近 5 分钟活跃账户、无会话账户、账户按最近活跃降序；新增单测覆盖边界（无会话、刚过期、吊销）
- [ ] 3.2 实现版本/设备/平台分布：仅统计未吊销会话，空值归「未知」，按数量降序；新增单测覆盖未知归并与吊销排除
- [ ] 3.3 实现 `DiagnosticsViewModel`：`StateFlow<UiState>` 保存最近成功数据、错误与更新时间；`startPolling()/stopPolling()` 采用 5 秒循环且失败不终止；Activity 通过 `repeatOnLifecycle(RESUMED)` 绑定前后台；新增 ViewModel 单测验证轮询启动、失败保留旧数据
- [ ] 3.4 实现配置页 Compose：地址与令牌输入、HTTPS 校验提示、已保存令牌掩码与「清除配置」、安全边界说明；验证 `assembleDebug` 与 `lintDebug` 通过
- [ ] 3.5 实现看板 Compose：顶部显示最后更新时间与设置入口，概览卡片、分布列表（带数量条）、可展开的账户/会话明细（账户标识掩码）；首次失败显示错误与重试按钮，后续失败保留数据并显示错误条；验证 `assembleDebug`、`lintDebug` 与全部单测通过

## 4. 集成验证

- [ ] 4.1 在模拟器或真机安装 debug APK，配置线上地址与 `ADMIN_TOKEN`，确认打开即刷新、每 5 秒更新、前后台切换时轮询停止/恢复；记录实际验证结果
- [ ] 4.2 验证错误路径：错误令牌显示 401 提示、清空服务端令牌场景显示 404 提示、断网显示网络异常且保留旧数据；确认界面与会话日志均无令牌明文
- [ ] 4.3 回归确认根工程 `.\gradlew.bat :app:testDebugUnitTest` 仍可运行（无需执行全量），确认 `server/` 的 `npm run build` 不受新增目录影响

## Workflow follow-up

- 验收通过后归档本变更，把 `diagnostics-console` 同步到主 specs。
- `add-server-diagnostics` 仍未归档；若先归档它，确认 `server-diagnostics` 主 spec 与本工具消费的接口一致。