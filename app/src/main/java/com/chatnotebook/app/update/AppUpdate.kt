package com.chatnotebook.app.update

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** 可下载的新版本；[fallbackUrl] 用于主地址下载失败时切换到另一来源。 */
internal data class AppUpdate(
    val version: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val fallbackUrl: String? = null,
)

/** 同时检查 GitHub 与 Gitee 的 Release，并下载最新安装包。 */
internal class AppUpdater(
    private val client: OkHttpClient = defaultClient(),
    private val endpoint: String = LATEST_RELEASE_URL,
    private val giteeBranchesEndpoint: String = GITEE_BRANCHES_URL,
    private val giteeContentsEndpoint: String = GITEE_CONTENTS_URL,
    private val latencyProbe: suspend (String) -> Long? = { url -> probeLatency(client, url) },
    private val downloadClient: OkHttpClient = defaultDownloadClient(),
) {
    /**
     * 返回可用的新版本；两个来源都不可达、没有新版本或缺少安装包时返回 null。
     * 两端都有同一新版本时，选下载速度更快的来源。
     */
    suspend fun latest(currentVersion: String): AppUpdate? = withContext(Dispatchers.IO) {
        val candidates = coroutineScope {
            val github = async { attempt { githubRelease() } }
            val gitee = async { attempt { giteeRelease() } }
            listOfNotNull(gitee.await(), github.await())
        }.filter { compareVersions(it.version, currentVersion) > 0 }
        if (candidates.isEmpty()) return@withContext null
        val newest = candidates.maxWithOrNull { left, right -> compareVersions(left.version, right.version) }
            ?: return@withContext null
        val sameVersion = candidates.filter { compareVersions(it.version, newest.version) == 0 }
        if (sameVersion.size == 1) return@withContext sameVersion.first()
        var best = sameVersion.first()
        var bestLatency = latencyProbe(best.apkUrl) ?: Long.MAX_VALUE
        for (candidate in sameVersion.drop(1)) {
            val latency = latencyProbe(candidate.apkUrl) ?: Long.MAX_VALUE
            if (latency < bestLatency) {
                best = candidate
                bestLatency = latency
            }
        }
        // Gitee 目录接口不返回文件大小，同版本时借用另一来源的大小，保证下载完成后能复用本地文件。
        val knownSize = sameVersion.firstNotNullOfOrNull { it.sizeBytes.takeIf { size -> size > 0L } }
        best.copy(
            sizeBytes = knownSize ?: best.sizeBytes,
            fallbackUrl = sameVersion.firstOrNull { it.apkUrl != best.apkUrl }?.apkUrl,
        )
    }

    private fun githubRelease(): AppUpdate? {
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val release = json.decodeFromString<ReleaseDto>(response.body?.string().orEmpty())
            val version = release.tagName.removePrefix("v").trim()
            val asset = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
                ?: return null
            return AppUpdate(version, asset.downloadUrl, asset.size)
        }
    }

    /** Gitee 仓库不存放源码，安装包位于 releases/<tag> 分支，通过分支与目录接口解析实际下载地址。 */
    private fun giteeRelease(): AppUpdate? {
        val branches = fetchJson(giteeBranchesEndpoint) { json.decodeFromString<List<BranchDto>>(it) }
            ?: return null
        val branch = branches.asSequence()
            .map { it.name }
            .filter { it.startsWith(RELEASE_BRANCH_PREFIX) && it.length > RELEASE_BRANCH_PREFIX.length }
            .maxWithOrNull { left, right ->
                compareVersions(left.removePrefix(RELEASE_BRANCH_PREFIX), right.removePrefix(RELEASE_BRANCH_PREFIX))
            }
            ?: return null
        val version = branch.removePrefix(RELEASE_BRANCH_PREFIX).removePrefix("v")
        // 必须用 releases/<tag> 分支取文件：同名 tag 指向不含文件的占位提交，按 ref=<tag> 查询会得到空目录。
        val contents = fetchJson("$giteeContentsEndpoint?ref=${encodeRef(branch)}") {
            json.decodeFromString<List<GiteeContentDto>>(it)
        } ?: return null
        val apk = contents.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) } ?: return null
        val downloadUrl = apk.downloadUrl ?: return null
        return AppUpdate(version, downloadUrl, apk.size ?: 0L)
    }

    private fun <T> fetchJson(url: String, decode: (String) -> T): T? = try {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) null
            else response.body?.string()?.let(decode)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        null
    }

    private fun attempt(block: () -> AppUpdate?): AppUpdate? = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        null
    }

    /** 下载安装包到 [targetDir]，返回已下载的文件；本地已有完整文件时直接复用。 */
    suspend fun download(
        update: AppUpdate,
        targetDir: File,
        onProgress: (Int) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        targetDir.mkdirs()
        val target = File(targetDir, "chat_notebook-${update.version}.apk")
        // 已完整下载过就直接复用，避免安装失败后再次点击时重复下载。
        if (target.isFile && update.sizeBytes > 0L && target.length() == update.sizeBytes) {
            return@withContext target
        }
        val sources = listOfNotNull(update.apkUrl, update.fallbackUrl).distinct()
        // 只有一个来源时再重试一次，覆盖瞬时断流；有两个来源时按主、备顺序尝试。
        val attempts = if (sources.size == 1) sources + sources else sources
        var lastError: IOException? = null
        for (source in attempts) {
            try {
                downloadFrom(source, target, update, onProgress)
                return@withContext target
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error as? IOException ?: IOException(error.message, error)
                target.delete()
            }
        }
        throw lastError ?: IOException("下载失败：没有可用的下载地址")
    }

    private fun downloadFrom(
        url: String,
        target: File,
        update: AppUpdate,
        onProgress: (Int) -> Unit,
    ) {
        onProgress(0)
        downloadClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("下载失败：HTTP ${response.code}")
            val body = response.body ?: throw IOException("下载失败：响应为空")
            val total = body.contentLength().takeIf { it > 0 } ?: update.sizeBytes
            target.outputStream().use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0) {
                            val percent = (copied * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
        }
        if (target.length() <= 0L) throw IOException("下载失败：文件为空")
    }
}

/**
 * 进程内共享的更新检查结果：应用启动时检查一次，侧边栏提示与设置页更新入口复用同一结果。
 * 检查失败或取消时不会标记完成，下次进入主界面仍可重试。
 */
internal object UpdateCheck {
    private val _available = MutableStateFlow<AppUpdate?>(null)
    val available: StateFlow<AppUpdate?> = _available.asStateFlow()

    private val mutex = Mutex()

    @Volatile
    private var checked = false

    /** 保证同一进程只发起一次检查；并发调用会等待同一结果。 */
    suspend fun ensureChecked(currentVersion: String) {
        if (checked) return
        mutex.withLock {
            if (checked) return
            _available.value = AppUpdater().latest(currentVersion)
            checked = true
        }
    }
}

/** 比较点分版本号，忽略前缀 v；无法解析的段按 0 处理。 */
internal fun compareVersions(left: String, right: String): Int {
    val a = versionParts(left)
    val b = versionParts(right)
    for (index in 0 until maxOf(a.size, b.size)) {
        val diff = (a.getOrNull(index) ?: 0) - (b.getOrNull(index) ?: 0)
        if (diff != 0) return diff
    }
    return 0
}

private fun versionParts(value: String): List<Int> =
    value.removePrefix("v")
        .trim()
        .split('.')
        .map { segment -> segment.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }

private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(3, TimeUnit.SECONDS)
    .readTimeout(5, TimeUnit.SECONDS)
    .callTimeout(10, TimeUnit.SECONDS)
    .build()

/** 下载大文件不能沿用检查更新时的 10 秒总超时，否则慢网会在下载中途被中断。 */
private fun defaultDownloadClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .callTimeout(0, TimeUnit.SECONDS)
    .build()

/** 用一次小范围分段请求粗略测量下载耗时，失败时返回 null。 */
private fun probeLatency(client: OkHttpClient, url: String): Long? {
    return try {
        val startNanos = System.nanoTime()
        val request = Request.Builder().url(url).header("Range", "bytes=0-65535").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.byteStream()?.use { input -> input.read(ByteArray(64 * 1024)) }
        }
        (System.nanoTime() - startNanos) / 1_000_000
    } catch (error: Exception) {
        null
    }
}

private const val LATEST_RELEASE_URL = "https://api.github.com/repos/itangwentian/chat-notebook/releases/latest"
// 显式取满一页：Gitee 默认每页 20 个分支，版本累积后最新分支会落到第二页导致漏检。
private const val GITEE_BRANCHES_URL = "https://gitee.com/api/v5/repos/vetang/chat_notebook_release_apk/branches?per_page=100"
private const val GITEE_CONTENTS_URL = "https://gitee.com/api/v5/repos/vetang/chat_notebook_release_apk/contents"
private const val RELEASE_BRANCH_PREFIX = "releases/"

private val json = Json { ignoreUnknownKeys = true }

@Serializable
private data class ReleaseDto(
    @SerialName("tag_name") val tagName: String,
    val assets: List<AssetDto> = emptyList(),
)

@Serializable
private data class AssetDto(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long = 0,
)

@Serializable
private data class BranchDto(val name: String)

@Serializable
private data class GiteeContentDto(
    val name: String,
    @SerialName("download_url") val downloadUrl: String? = null,
    /** Gitee 目录接口对文件返回 null，只有部分场景才给出大小。 */
    val size: Long? = null,
)

/** 分支名带 `/`，作为查询参数时需要编码，避免被接口当作路径截断。 */
private fun encodeRef(branch: String): String =
    java.net.URLEncoder.encode(branch, Charsets.UTF_8.name())