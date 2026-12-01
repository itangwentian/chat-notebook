package com.chatnotebook.app.share

import com.chatnotebook.app.data.LinkCardRecord

/**
 * 两级链接抓取：先走轻量 HTTP，拿不到有效结果时再交给会在 WebView 中执行脚本的兜底实现。
 * 兜底为空或未配置时保持 null，由调用方回退显示链接原文。
 */
internal class LinkPreviewService(
    private val http: LinkPreviewFetcher = LinkPreview(),
    private val fallback: LinkPreviewFetcher? = null,
) : LinkPreviewFetcher {
    override suspend fun fetch(url: String): LinkCardRecord? =
        http.fetch(url) ?: fallback?.fetch(url)
}
