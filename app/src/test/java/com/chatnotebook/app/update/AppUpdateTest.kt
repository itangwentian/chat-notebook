package com.chatnotebook.app.update

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppUpdateTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun compareVersionsHandlesPrefixAndMissingSegments() {
        assertTrue(compareVersions("1.1.6", "1.1.5") > 0)
        assertTrue(compareVersions("v1.2.0", "1.1.9") > 0)
        assertTrue(compareVersions("1.10.0", "1.9.9") > 0)
        assertEquals(0, compareVersions("1.1.5", "v1.1.5"))
        assertEquals(0, compareVersions("1.1", "1.1.0"))
    }

    @Test
    fun latestReturnsNewerReleaseWithApkAsset() = runTest {
        val apkUrl = server.url("/apk")
        routes(
            "/github/latest" to MockResponse().setBody(
                """
                {"tag_name":"v1.1.6","assets":[
                  {"name":"notes.txt","browser_download_url":"https://example.com/notes.txt","size":1},
                  {"name":"chat_notebook-1.1.6.apk","browser_download_url":"$apkUrl","size":123}
                ]}
                """.trimIndent(),
            ),
            "/gitee/branches" to MockResponse().setBody("[]"),
        )

        val update = updater().latest("1.1.5")

        assertNotNull(update)
        assertEquals("1.1.6", update?.version)
        assertEquals(apkUrl.toString(), update?.apkUrl)
        assertEquals(123L, update?.sizeBytes)
    }

    @Test
    fun latestReturnsNullWhenReleaseIsNotNewer() = runTest {
        routes(
            "/github/latest" to MockResponse().setBody(
                """{"tag_name":"v1.1.5","assets":[{"name":"app.apk","browser_download_url":"${server.url("/apk")}","size":1}]}""",
            ),
            "/gitee/branches" to MockResponse().setBody("""[{"name":"releases/v1.1.5"}]"""),
        )

        assertNull(updater().latest("1.1.5"))
    }

    @Test
    fun latestReturnsNullWhenEndpointIsUnavailable() = runTest {
        routes()

        assertNull(updater().latest("1.1.5"))
    }

    @Test
    fun publishSharesUpdateWithSidebarBadge() = runTest {
        UpdateCheck.reset()
        try {
            assertNull(UpdateCheck.available.value)

            UpdateCheck.publish(AppUpdate("1.4.4", "https://example.com/app.apk", 1024))

            assertEquals("1.4.4", UpdateCheck.available.value?.version)
        } finally {
            UpdateCheck.reset()
        }
    }

    @Test
    fun checkMarksSourcesUnreachableWhenAllRequestsFail() = runTest {
        routes()

        val result = updater().check("1.1.5")

        assertNull(result.update)
        assertFalse(result.reachable)
    }

    @Test
    fun checkMarksReachableWhenNoNewerRelease() = runTest {
        routes(
            "/github/latest" to MockResponse().setBody("""{"tag_name":"v1.1.5","assets":[]}"""),
            "/gitee/branches" to MockResponse().setBody("[]"),
        )

        val result = updater().check("1.1.5")

        assertNull(result.update)
        assertTrue(result.reachable)
    }

    @Test
    fun latestReturnsNullWithoutApkAsset() = runTest {
        routes(
            "/github/latest" to MockResponse().setBody("""{"tag_name":"v1.1.6","assets":[]}"""),
            "/gitee/branches" to MockResponse().setBody("[]"),
        )

        assertNull(updater().latest("1.1.5"))
    }

    @Test
    fun latestReadsGiteeApkFromReleaseBranchRef() = runTest {
        val apkUrl = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/v1.4.0/chat_notebook-1.4.0.apk"
        val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                paths += path
                return when {
                    path.startsWith("/gitee/branches") ->
                        MockResponse().setBody("""[{"name":"releases/v1.4.0"}]""")
                    path.startsWith("/gitee/contents") ->
                        MockResponse().setBody(
                            """[{"name":"chat_notebook-1.4.0.apk","download_url":"$apkUrl","size":null}]""",
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val update = updater().latest("1.1.5")

        assertEquals("1.4.0", update?.version)
        assertEquals(apkUrl, update?.apkUrl)
        assertEquals(0L, update?.sizeBytes)
        assertTrue(
            paths.any { it.startsWith("/gitee/contents") && it.contains("ref=releases%2Fv1.4.0") },
        )
    }

    @Test
    fun latestUsesGiteeWhenGithubIsUnavailable() = runTest {
        val apkUrl = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/v1.4.0/chat_notebook-v1.4.0.apk"
        routes(
            "/gitee/branches" to MockResponse().setBody(
                """[{"name":"master"},{"name":"releases/v1.4.0"}]""",
            ),
            "/gitee/contents" to MockResponse().setBody(
                """[{"name":"chat_notebook-v1.4.0.apk","download_url":"$apkUrl"}]""",
            ),
        )

        val update = updater().latest("1.1.5")

        assertNotNull(update)
        assertEquals("1.4.0", update?.version)
        assertEquals(apkUrl, update?.apkUrl)
    }

    @Test
    fun latestPicksNewestVersionAcrossSources() = runTest {
        val githubUrl = server.url("/gh.apk")
        val giteeUrl = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/v1.3.5/chat_notebook-v1.3.5.apk"
        routes(
            "/github/latest" to MockResponse().setBody(
                """{"tag_name":"v1.4.0","assets":[{"name":"chat_notebook-1.4.0.apk","browser_download_url":"$githubUrl","size":10}]}""",
            ),
            "/gitee/branches" to MockResponse().setBody("""[{"name":"releases/v1.3.5"}]"""),
            "/gitee/contents" to MockResponse().setBody(
                """[{"name":"chat_notebook-v1.3.5.apk","download_url":"$giteeUrl"}]""",
            ),
        )

        val update = updater().latest("1.1.5")

        assertEquals("1.4.0", update?.version)
        assertEquals(githubUrl.toString(), update?.apkUrl)
    }

    @Test
    fun latestSelectsHighestGiteeReleaseBranch() = runTest {
        val apkUrl = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/v1.10.0/chat_notebook-v1.10.0.apk"
        routes(
            "/gitee/branches" to MockResponse().setBody(
                """[{"name":"master"},{"name":"releases/v1.9.0"},{"name":"releases/v1.10.0"}]""",
            ),
            "/gitee/contents" to MockResponse().setBody(
                """[{"name":"chat_notebook-v1.10.0.apk","download_url":"$apkUrl"}]""",
            ),
        )

        val update = updater().latest("1.1.5")

        assertEquals("1.10.0", update?.version)
    }

    @Test
    fun latestPrefersFasterSourceWhenVersionsTie() = runTest {
        val githubUrl = server.url("/gh.apk").toString()
        val giteeUrl = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/v1.2.0/chat_notebook-v1.2.0.apk"
        routes(
            "/github/latest" to MockResponse().setBody(
                """{"tag_name":"v1.2.0","assets":[{"name":"chat_notebook-1.2.0.apk","browser_download_url":"$githubUrl","size":10}]}""",
            ),
            "/gitee/branches" to MockResponse().setBody("""[{"name":"releases/v1.2.0"}]"""),
            "/gitee/contents" to MockResponse().setBody(
                """[{"name":"chat_notebook-v1.2.0.apk","download_url":"$giteeUrl"}]""",
            ),
        )
        val latency: suspend (String) -> Long? = { url -> if (url.contains("gitee.com")) 20L else 80L }

        val update = updater(latency).latest("1.1.5")

        assertEquals(giteeUrl, update?.apkUrl)
        assertEquals(githubUrl, update?.fallbackUrl)
        // Gitee 不返回大小，沿用同版本 GitHub 资源的大小以便复用已下载文件。
        assertEquals(10L, update?.sizeBytes)
    }

    @Test
    fun downloadFallsBackToAlternateSourceWhenPrimaryFails() = runTest {
        val bytes = ByteArray(1024) { (it % 41).toByte() }
        routes(
            "/primary" to MockResponse().setResponseCode(500),
            "/fallback" to MockResponse().setBody(Buffer().write(bytes)),
        )
        val dir = Files.createTempDirectory("update").toFile()
        val update = AppUpdate(
            "1.1.6",
            server.url("/primary").toString(),
            bytes.size.toLong(),
            fallbackUrl = server.url("/fallback").toString(),
        )

        val file = updater().download(update, dir)

        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals(2, server.requestCount)
        dir.deleteRecursively()
    }

    @Test
    fun downloadRetriesSingleSourceOnceWhenTransferInterrupted() = runTest {
        val bytes = ByteArray(2048) { (it % 53).toByte() }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (calls.incrementAndGet() == 1) {
                    MockResponse().setResponseCode(500)
                } else {
                    MockResponse().setBody(Buffer().write(bytes))
                }
        }
        val dir = Files.createTempDirectory("update").toFile()
        val update = AppUpdate("1.1.6", server.url("/apk").toString(), bytes.size.toLong())

        val file = updater().download(update, dir)

        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals(2, server.requestCount)
        dir.deleteRecursively()
    }

    @Test
    fun downloadWritesApkAndReportsProgress() = runTest {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val dir = Files.createTempDirectory("update").toFile()
        val progress = mutableListOf<Int>()
        val update = AppUpdate("1.1.6", server.url("/apk").toString(), bytes.size.toLong())

        val file = updater().download(update, dir) { progress += it }

        assertTrue(file.isFile)
        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals(100, progress.last())
        dir.deleteRecursively()
    }

    @Test
    fun downloadReusesExistingCompleteApkWithoutRequest() = runTest {
        val dir = Files.createTempDirectory("update").toFile()
        val bytes = ByteArray(4096) { (it % 97).toByte() }
        val target = File(dir, "chat_notebook-1.1.6.apk").apply { writeBytes(bytes) }
        val update = AppUpdate("1.1.6", server.url("/apk").toString(), bytes.size.toLong())

        val file = updater().download(update, dir)

        assertEquals(target.absolutePath, file.absolutePath)
        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals(0, server.requestCount)
        dir.deleteRecursively()
    }

    @Test
    fun downloadRedownloadsWhenExistingApkIsIncomplete() = runTest {
        val dir = Files.createTempDirectory("update").toFile()
        File(dir, "chat_notebook-1.1.6.apk").writeBytes(ByteArray(10))
        val bytes = ByteArray(512) { (it % 31).toByte() }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val update = AppUpdate("1.1.6", server.url("/apk").toString(), bytes.size.toLong())

        val file = updater().download(update, dir)

        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals(1, server.requestCount)
        dir.deleteRecursively()
    }

    /** 按路径前缀返回固定响应，避免并行请求依赖 enqueue 顺序。 */
    private fun routes(vararg pairs: Pair<String, MockResponse>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return pairs.firstOrNull { path.startsWith(it.first) }?.second
                    ?: MockResponse().setResponseCode(404)
            }
        }
    }

    private fun updater(latencyProbe: suspend (String) -> Long? = { 0L }) = AppUpdater(
        client = OkHttpClient(),
        endpoint = server.url("/github/latest").toString(),
        giteeBranchesEndpoint = server.url("/gitee/branches").toString(),
        giteeContentsEndpoint = server.url("/gitee/contents").toString(),
        latencyProbe = latencyProbe,
    )
}