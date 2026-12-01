# Design

## 抓取结果用「可空卡片」表达有效与无效

`LinkPreview.fetch` 改为返回 `LinkCardRecord?`：页面提供 Open Graph / `<title>` 标题或任意可用简介时返回卡片；请求失败、超时、非 2xx，或标题与简介都缺失时返回 `null`。调用方据此决定是否写入 `linkCard` 字段，气泡在字段为空时自然显示原始文字，无需额外的展示分支。

## 手动发送与分享共用同一条解析路径

`ChatViewModel.send()` 在非编辑状态且没有附件时，用已有的 `SharedContent.linkInText` 取出第一个链接并抓取卡片；分享流程保持原逻辑。两者都把结果传给 `ChatRepository.sendMessage` 的 `linkCard` 参数，因此卡片持久化、同步与长按菜单无需改动。

## 抓取时机

沿用分享流程的同步抓取（带 3～5 秒短超时），在消息落库前完成，避免发送后异步补写卡片带来的额外存储更新与同步版本推进。抓取失败只影响卡片字段，不阻断消息发送。