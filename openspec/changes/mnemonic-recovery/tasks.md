# Tasks

## 1. BIP39 词表与编解码

- [x] 1.1 引入官方 BIP39 英文词表到 `app/src/main/assets/bip39/english.txt`，新增测试校验 2048 行、全小写、无重复与官方 SHA-256；运行该测试通过。
- [x] 1.2 实现助记词编解码：16 字节熵 → 12 词、词序列 → 熵并验证校验位；接受大小写与任意空白，拒绝数量不足、词表外单词与校验位错误。用官方测试向量与错误用例验证。

## 2. P-256 密钥派生

- [x] 2.1 实现 secp256r1 标量点乘与「熵 → P-256 密钥对」；新增差分测试：对多组 JCA 随机密钥对用私钥标量恢复公钥，与 `ECPublicKey.w` 和 SPKI 字节一致。
- [x] 2.2 在 `CloudCrypto` 中移除 `RecoveryFile`、PBKDF2、AES-GCM 与二维码编解码，改为暴露助记词派生入口；用固定熵验证派生结果与 `accountId` 稳定，并保留签名/验签探针测试。

## 3. 身份存储

- [x] 3.1 `CloudIdentityStore.create` 改为返回「身份 + 12 个助记词」，并把助记词熵经 `SecretBox` 加密保存；测试创建后可再次读取相同助记词，`clearIdentity` 后不可读。
- [x] 3.2 新增 `importMnemonic` 与 `viewMnemonic`：替换本机身份并清除旧令牌；错误助记词不写入任何密钥材料；旧身份（无加密熵）返回空。更新 `CloudIdentityStoreTest` 并运行通过。
- [x] 3.3 删除 `importRecovery`/`exportRecovery`、`PairingQr` 与 `com.google.zxing:core` 依赖；同步更新 `CloudSyncScheduler`。运行 `.\gradlew.bat :app:assembleDebug` 通过且无残留引用。

## 4. 界面

- [x] 4.1 创建身份后展示带序号的 12 个助记词与离线保管警告，必须确认「我已抄写」才能关闭；提供复制按钮并提示剪贴板风险。Compose 测试验证未确认不能关闭、词序正确。
- [x] 4.2 将「导入恢复文件」对话框改为「导入助记词」：单个多行输入框、无口令，实时显示已识别词数并在数量/词表/校验位错误时禁用导入。Compose 测试覆盖成功与错误提示。
- [x] 4.3 新增「查看助记词」入口（仅助记词身份可用），为旧身份显示无法导出与换机限制说明；删除导出恢复文件、恢复口令与二维码对话框及相关状态。更新 `CloudSyncSettingsTest` 并通过。
- [x] 4.4 助记词导入成功后自动登录并开始同步；登录失败时保留身份、显示失败原因并允许手动重试。Compose 或调度器测试覆盖成功与失败两条路径。

## 5. 文档与规范

- [x] 5.1 更新隐私政策、用户协议、README、ABOUT 与 `server/docs/API.md`：把恢复文件/恢复口令/二维码改为 12 个助记词；全文检索确认无旧恢复方式残留（历史更新记录除外）。
- [x] 5.2 修正未归档的 `add-cloud-note-sync` 中 `cloud-sync-identity` 的 spec 与 design 恢复描述，避免与新的 `cloud-identity-mnemonic` 能力冲突；运行 `npx --yes @fission-ai/openspec@2.0.0 validate add-cloud-note-sync --strict --no-interactive` 通过。

## 6. 验证

- [x] 6.1 运行 `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`，全部通过。
- [ ] 6.2 在模拟器或真机走通：创建身份 → 记录 12 个词 → 清除身份 → 输入助记词导入 → 自动登录成功且 `accountId` 与创建时一致；断网导入时身份保留、登录失败提示可重试；旧恢复文件导入被拒绝；升级前的旧身份仍可登录（记录未执行项）。
- [x] 6.3 运行 `npx --yes @fission-ai/openspec@2.0.0 validate mnemonic-recovery --strict --no-interactive`，结果为有效。

## Workflow follow-up

- 评审通过后归档本变更，并同步主规范。

## 实施记录

- 1.1–1.2：`app/src/main/assets/bip39/english.txt` 为官方英文词表（2048 行，SHA-256 `2f5eed53…dbda`）；`Bip39Test` 覆盖词表完整性、官方向量、大小写/空白与错误输入。
- 2.1–2.2：`Secp256r1` 以 Jacobian 坐标实现标量乘，`CloudCryptoTest` 对多组 JCA 随机密钥对做差分校验并通过；固定熵派生结果与 `accountId` 稳定。
- 3.1–3.2：`CloudIdentityStore` 创建返回助记词并加密保存熵，支持 `importMnemonic`、`viewMnemonic`；`CloudIdentityStoreTest` 覆盖恢复、替换、错误助记词与旧身份。
- 3.3：删除 `RecoveryFile`、PBKDF2/AES-GCM、`PairingQr` 与 ZXing 依赖；`assembleRelease` 通过且无残留引用。
- 4.1–4.4：创建后强制展示并确认抄写；导入对话框无口令、实时校验；新增查看助记词与旧身份提示；导入成功后自动登录，失败保留身份。`CloudSyncSettingsTest` 与 `CloudSyncImportTest` 覆盖。
- 5.1–5.2：隐私政策、用户协议、README、ABOUT、`server/docs/API.md`/`deploy.md` 已改为助记词；`add-cloud-note-sync` 的 identity/privacy spec 与 design 已同步。
- 6.1：`.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` 通过。
- 6.3：`npx --yes @fission-ai/openspec@2.0.0 validate mnemonic-recovery --strict --no-interactive` 通过。
- 6.2 未执行：本轮未在模拟器或真机上走完整手工流程（模拟器在线但未做 UI 操作），留待设备验证。
