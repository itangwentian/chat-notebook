# Tasks

## 1. 实现

- [x] 1.1 `LinkPreview.fetch` 返回可空卡片：请求失败、超时、非 2xx 或页面既无标题也无简介时返回 `null`，不再回退「域名 + 完整链接」卡片
- [x] 1.2 `ChatViewModel.send()` 在非编辑、无附件时解析文字中的第一个链接并抓取卡片，随消息保存
- [x] 1.3 分享流程沿用同一抓取语义，抓取失败时保留分享的链接原文
- [x] 1.4 气泡正文中的 `http`/`https` 链接加可点击注解，点击调用系统打开；多选模式下不响应链接点击

## 2. 验证

- [x] 2.1 更新 `LinkPreviewTest`：404、超时、无标题与简介页面返回 `null`，正常页面仍解析标题与简介
- [x] 2.2 新增 `ChatViewModelTest`：手动输入链接生成卡片；抓取失败时保留原文且不生成卡片
- [x] 2.3 `gradlew :app:testDebugUnitTest --tests com.chatnotebook.app.share.LinkPreviewTest --tests com.chatnotebook.app.ui.ChatViewModelTest` 通过