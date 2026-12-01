# Proposal

## Why

助记词是恢复云端账户的唯一凭据。当前在设置页点击「查看助记词」会直接解密并展示 12 个单词，任何人短暂拿到已解锁的设备即可抄走助记词并永久控制该账户。导出属于高风险操作，应当要求通过系统已有的锁屏密码、指纹或人脸验证，而不是依赖应用自身再记一个口令。

现在适合处理：v1.3.0 已把身份恢复统一为 12 个英文助记词，并保留单一的「查看助记词」入口，暴露面收敛、改动范围可控；AndroidX Biometric 可以统一覆盖 API 26+ 的指纹、人脸与锁屏密码。

## What Changes

- 在「查看助记词」入口前置系统级身份验证：调用系统 BiometricPrompt，支持锁屏密码（PIN/图案/密码）与已录入的指纹、人脸。
- 每次导出都必须重新验证，不提供「本次会话内免验证」或「记住 X 分钟」；验证取消或失败时不展示任何助记词。
- 设备未设置锁屏密码时阻止导出，并引导用户先到系统设置启用锁屏；设备有锁屏但生物识别不可用或未录入时自动使用锁屏密码。
- 只有验证成功后才解密助记词；关闭展示后清除明文，不在日志、偏好或记录目录中留下痕迹。
- 新增可注入的设备认证网关抽象，便于单元测试，并为后续其他敏感导出复用。
- 引入 `androidx.biometric` 依赖，`MainActivity` 由 `ComponentActivity` 调整为 `FragmentActivity`（`FragmentActivity` 继承 `ComponentActivity`，Compose 用法不变）。
- 不修改助记词的生成、校验、加密存储与恢复流程，不修改服务端。

**BREAKING**：无。对已安装用户仅增加一次系统验证步骤。

## Capabilities

### New Capabilities

- `cloud-identity-security`: 规定云端身份敏感材料（当前为助记词）的查看或导出必须经过系统级身份验证，以及设备能力降级、验证失败处理与明文最小暴露的行为边界。

### Modified Capabilities

无。`cloud-identity-mnemonic` 仍由进行中的 mnemonic-recovery 变更提供，本变更只新增安全门禁，不修改其生成、校验与恢复要求。

## Impact

- 客户端：`CloudSyncPanel` 的查看助记词入口、`CloudSyncScheduler.viewMnemonic` 调用链、`MainActivity` 基类、`app/build.gradle.kts` 依赖。
- 新增：设备认证网关（接口 + AndroidX Biometric 实现）及其单元测试。
- 不涉及：服务端、同步协议、快照格式、现有加密存储格式。
- 兼容性：API 26+；无生物识别硬件的设备使用锁屏密码；未设置锁屏的设备无法导出助记词，但创建身份、查看「旧身份不支持助记词」提示与其他功能不受影响。
- 安全边界：本变更是系统授权的界面门禁，不能阻止已 root、开启 USB 调试且具备设备控制权的攻击者读取应用私有数据。
