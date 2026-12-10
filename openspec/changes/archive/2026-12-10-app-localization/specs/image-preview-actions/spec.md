# Spec Delta

## MODIFIED Requirements

### Requirement: 保存图片到本地相册

点击保存按钮时，系统 SHALL 把预览的图片以原始内容写入系统相册，生成不覆盖其他文件的新条目。Android 10 及以上 MUST 通过 MediaStore 写入且不请求存储权限；Android 8–9 MUST 先请求存储权限，拒绝后提示未保存。保存成功 SHALL 提示“已保存到相册”；失败 SHALL 以当前界面语言给出错误提示且不得崩溃。重复保存 SHALL 生成多张图片而不是覆盖已有条目。

#### Scenario: 保存成功
- **WHEN** 图片已加载，用户点击保存按钮且权限满足
- **THEN** 相册中新增该图片，界面提示已保存

#### Scenario: Android 8–9 拒绝授权
- **WHEN** 系统版本低于 10 且用户拒绝存储权限
- **THEN** 不写入相册，提示需要权限才能保存，应用保持正常

#### Scenario: 保存失败
- **WHEN** 附件读取失败或相册写入失败
- **THEN** 提示保存失败，预览保持打开，用户可重试或关闭

#### Scenario: 英文界面保存失败
- **WHEN** 英文系统下相册写入失败
- **THEN** 界面显示英文失败提示，不出现中文错误文案