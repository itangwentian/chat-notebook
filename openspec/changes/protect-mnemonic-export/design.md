# Design

## Context

当前「查看助记词」调用链为 `CloudSyncPanel` → `CloudSyncScheduler.viewMnemonic()` → `CloudIdentityStore.viewMnemonic()`，点击后直接从 Android Keystore 加密的偏好中解密并展示 12 个单词，没有任何系统身份验证。`MainActivity` 继承 `ComponentActivity`，`minSdk 26`、`targetSdk 35`，项目尚无 `androidx.biometric` 依赖。助记词密文与私钥都使用应用级 SecretBox 加密，密钥不要求用户认证。

约束：
- 必须覆盖指纹、人脸与锁屏密码，且 API 26 起可用。
- 不改变助记词的生成、校验、加密存储和恢复流程。
- 不改服务端。
- 现有 Compose 单 Activity 结构应保持不变。

## Goals / Non-Goals

**Goals:**
- 在解密助记词之前完成一次系统级身份验证，验证结果不缓存。
- 按设备能力在生物识别与锁屏凭据之间选择可用方式，并对不可用情况给出可操作反馈。
- 认证逻辑与 Compose 解耦，可在单元测试中注入假实现。
- 明文只在验证成功后产生，并在界面关闭时清除。

**Non-Goals:**
- 不把助记词加密密钥升级为 `setUserAuthenticationRequired` 的 Keystore 密钥（见 Open Questions）。
- 不增加应用自定义口令、PIN 或「记住 X 分钟」。
- 不启用 `FLAG_SECURE` 阻止截图；用户仍可自行截屏备份助记词。
- 不改变创建身份后首次展示助记词的流程（创建完成后必须当场抄写，不额外插入验证）。
- 不覆盖 root、USB 调试或具备设备控制权的攻击者。

## Decisions

### 1. 使用 AndroidX Biometric 1.1.0 作为统一验证入口

- 选择 `androidx.biometric:biometric:1.1.0`（当前稳定版）。它封装了 API 28+ 的框架 `BiometricPrompt` 与更低版本的指纹兼容实现，并支持指纹、人脸（`BIOMETRIC_WEAK`）和锁屏凭据。
- 备选与淘汰原因：
  - 自研 `FingerprintManager`：API 28 起废弃，无法覆盖人脸和锁屏密码，淘汰。
  - 仅用 `KeyguardManager.createConfirmDeviceCredentialIntent`：只能验证锁屏密码，无法使用指纹/人脸，作为生物识别不可用时的降级路径。
  - 应用自定义口令：违背需求，也增加用户记忆负担，淘汰。
- API 差异处理：
  - API 30+：`setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)`，一次系统提示内可切换生物识别或锁屏凭据。
  - API 26–29：`setAllowedAuthenticators(BIOMETRIC_WEAK)` 显示生物识别；当生物识别不可用、未录入或锁定，改用 `KeyguardManager` 的锁屏确认界面，保证锁屏密码始终可用。
- `BiometricPrompt` 需要 `FragmentActivity`，因此 `MainActivity` 改为继承 `androidx.fragment.app.FragmentActivity`；它本身继承 `ComponentActivity`，`setContent` 与现有 Compose 结构不受影响。

### 2. 验证作为界面门禁，不绑定 CryptoObject

- 采用「验证成功后调用现有 `viewMnemonic()` 解密」的方式，不为助记词引入认证绑定的加密密钥。
- 原因：Keystore 的 auth-per-use 密钥只支持强生物识别，而大量设备的人脸解锁属于 `BIOMETRIC_WEAK`；设备凭据与生物识别组合的 per-use 密钥仅 API 30+ 可用，无法满足 `minSdk 26` 与「人脸可用」的要求。
- 取舍：本方案防止设备被他人临时持有时导出助记词，但不抵抗 root 或调试提取；这一点需要在文档与发布说明中明示。
- 现有的 Keystore 静态加密保持不变，旧数据无需迁移。

### 3. 抽象可注入的设备认证网关

- 新增接口 `DeviceAuthGate`，输入为当前 `Activity`，输出为封闭结果：
  - `Success`：系统确认验证成功；
  - `Cancelled`：用户取消或返回；
  - `Unavailable(reason)`：无锁屏、无可用认证方式或系统服务不可用；
  - `Failed(reason)`：验证失败、锁定或发生错误。
- Compose 层只依赖接口；Android 实现负责选择 `BiometricPrompt` 或锁屏确认界面，并绑定 Activity 生命周期。
- 单元测试注入假实现，覆盖成功、取消、不可用、失败与旧身份分支；系统提示本身通过真机手测验证。

### 4. 明文生命周期与清除

- 只有 `Success` 后才调用 `CloudSyncScheduler.viewMnemonic()`；验证前不读取密文。
- 助记词只保存在展示对话框的 Compose 状态中；关闭对话框、离开设置页或 Activity 重建时置空。
- 不在日志、偏好、快照或异常信息中记录助记词明文。

### 5. 无锁屏旧身份与异常分支

- 点击「查看助记词」时先判断 `hasMnemonic`；旧身份直接展示既有说明，不发起系统验证。
- 设备未设置锁屏：不发起验证，提示先设置锁屏；创建身份与同步功能不受影响。
- 生物识别锁定：提示稍后重试或使用锁屏密码；API 30+ 由系统提示直接提供切换。

### 6. 删除云端账户复用同一验证

- 新增 `requestDeviceAuth` 把认证结果统一映射为「允许 / 取消 / 提示」，删除云端账户与查看助记词共用 `DeviceAuthGate`。
- 用户确认删除后才发起系统验证；只有 `Success` 才调用 `scheduler.deleteAccount()`。
- 取消静默中止；不可用与失败展示原因；三种拒绝路径都不清除本机身份、登录状态与服务器数据。

## 验证与测试策略

- 单元测试：认证网关选择逻辑（有/无生物识别、有/无锁屏）、UI 状态机（成功才解密、取消/失败不解密、旧身份不弹验证）、删除账户的四种验证结果映射。
- Compose 测试：注入假网关，断言「查看助记词」在 `Success` 前不显示任何单词、关闭后状态清空。
- 真机手测矩阵：指纹、人脸（弱生物识别）、锁屏密码、无录入、连续失败锁定、取消、无锁屏设备、旧身份。
- 回归：`gradlew.bat :app:testDebugUnitTest` 与 `:app:lintDebug`；Robolectric 无法渲染系统验证界面，相关路径不纳入自动化。

## Risks / Trade-offs

- [弱生物识别安全性有限] → 按需求允许人脸等 `BIOMETRIC_WEAK`，并在文档说明其安全等级低于强生物识别；不满足时可只录入指纹。
- [OEM 实现差异] → 统一使用 AndroidX Biometric，并在 API 26–29 保留 `KeyguardManager` 降级路径；真机矩阵覆盖主流厂商。
- [界面验证不等于加密保护] → 明示安全边界；后续可按 Open Question 升级为认证绑定密钥。
- [Activity 基类调整影响面] → `FragmentActivity` 兼容 `ComponentActivity` 的 Compose、生命周期与 ActivityResult 用法；用现有测试与构建验证。
- [依赖体积] → 仅引入 `androidx.biometric` 及其传递依赖，不新增其他 SDK。
- [验证期间 Activity 重建] → `BiometricPrompt` 与 `FragmentActivity` 生命周期绑定，重建后要求重新验证，符合「不缓存」要求。

## Migration Plan

- 仅客户端升级，无数据格式变更，无服务端改动。
- 升级后首次查看助记词即要求系统验证；旧身份仍显示无法导出的说明。
- 回滚只需回退版本，不影响已保存的身份与密文。

## Open Questions

- 是否在后续版本把助记词密文改为需系统认证的 Keystore 密钥（认证绑定），以抵抗具备 root 权限的提取；该决定不改变本规格的行为要求，可在实现后单独评估。
