# Spec Delta

## MODIFIED Requirements

### Requirement: 导出内容完整性

Markdown SHALL 以 UTF-8 写入完整文档正文；PDF SHALL 按页面宽度自动换行并分页，覆盖全部正文；PNG SHALL 绘制完整正文，若在可读字号下超出单张图片高度上限，SHALL 明确提示改用 PDF 或 Markdown，不得静默截断。任一格式写入失败 SHALL 以当前界面语言显示错误，不破坏已保存的文档记录。

#### Scenario: 长文档导出 PDF
- **WHEN** 文档正文超过一页
- **THEN** PDF 自动分页并包含全部正文

#### Scenario: 过长文档导出 PNG
- **WHEN** 文档在最小可读字号下仍超过 PNG 高度上限
- **THEN** 系统提示导出失败并建议改用 PDF 或 Markdown

#### Scenario: 英文界面导出失败
- **WHEN** 英文系统下 PDF 写入失败
- **THEN** 结果页显示英文失败提示，不出现中文错误文案