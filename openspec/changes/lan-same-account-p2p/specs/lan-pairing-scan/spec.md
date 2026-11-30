# lan-pairing-scan Specification

## REMOVED Requirements

### Requirement: 相机扫码使用可解码的完整图像

**Reason**: 扫码配对整体移除，局域网设备通过同一云端身份的 mDNS/NSD 自动发现，不再需要相机扫码。

**Migration**: 升级后删除相机权限与扫码入口；已配对设备无需任何操作即可自动发现。

### Requirement: 识别失败提示区分原因

**Reason**: 不再存在二维码识别流程，相关失败提示与“从图片识别”引导一并移除。

**Migration**: 局域网面板改为展示发现状态与连接失败原因（如未登录、未发现设备）。

### Requirement: 图片识别与相机扫码行为一致

**Reason**: 相册识别配对二维码的入口随扫码配对一起移除。

**Migration**: 无需迁移；设备发现完全自动化。

### Requirement: 配对照片临时文件及时清理

**Reason**: 不再拍摄或保存配对照片，临时文件清理逻辑失去存在前提。

**Migration**: 移除相关代码与缓存清理逻辑即可，不影响历史笔记。