# Design

## 背景

`UpdatePanel` 在进入设置页时用 `AppUpdater.latest()` 检查更新，因此主界面无法获知是否存在新版本。启动提示需要跨界面共享同一检测结果，同时不能引入额外的重复请求。

## 决策

- 在 `update/AppUpdate.kt` 中新增 `UpdateCheck` 单例，持有 `StateFlow<AppUpdate?>` 结果，并用互斥锁保证每次进程启动只执行一次 `AppUpdater.latest()`。
- `MainActivity` 在已同意隐私政策的主界面组合中触发 `UpdateCheck.ensureChecked(BuildConfig.VERSION_NAME)`，并收集结果传给 `ChatScreen`。
- `ChatScreen` 通过可选参数接收可用版本号，侧边栏据此决定齿轮颜色与“有新版本”标记；参数默认空值，保持现有调用与测试兼容。
- 侧边栏提示仅使用颜色和小号标记，不弹窗、不打断输入；检查失败或没有新版本时维持原样式。
- `UpdatePanel` 进入设置页时优先读取共享结果，没有结果时回退到原有检查逻辑，保证在启动检查尚未完成时仍能展示更新。

## 风险

- 网络不可达时启动检查返回空结果，进程存活期间不会再次检查；用户仍可通过进入设置页触发重新检查，不影响更新能力。
- 隐私政策未同意前不发起网络检查，符合最小化采集原则。