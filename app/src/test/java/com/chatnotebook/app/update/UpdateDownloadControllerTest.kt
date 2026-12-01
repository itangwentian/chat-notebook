package com.chatnotebook.app.update

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UpdateDownloadControllerTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val update = AppUpdate("1.9.0", "https://example.com/app.apk", 3)

    private fun controller(
        downloader: suspend (AppUpdate, File, (Int) -> Unit) -> File,
    ) = UpdateDownloadController(CoroutineScope(UnconfinedTestDispatcher()), downloader)

    @Test
    fun downloadContinuesAndKeepsProgressWhenCallerIsGone() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val controller = controller { update, directory, onProgress ->
            onProgress(35)
            gate.await()
            File(directory, "chat_notebook-${update.version}.apk").apply {
                parentFile?.mkdirs()
                writeText("apk")
            }
        }

        controller.start(context, update)

        // 调用方退出后任务仍在进程级作用域中运行，进度可被再次进入的界面读取。
        assertEquals(UpdateDownloadStatus.Downloading, controller.state.value.status)
        assertEquals(35, controller.state.value.progress)

        gate.complete(Unit)

        assertEquals(UpdateDownloadStatus.Ready, controller.state.value.status)
        assertEquals(100, controller.state.value.progress)
        assertTrue(controller.state.value.file!!.isFile)
    }

    @Test
    fun repeatingStartWhileDownloadingDoesNotRestart() = runBlocking {
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val controller = controller { _, directory, onProgress ->
            calls += 1
            onProgress(10)
            gate.await()
            File(directory, "app.apk").apply {
                parentFile?.mkdirs()
                writeText("apk")
            }
        }

        controller.start(context, update)
        controller.start(context, update)

        assertEquals(1, calls)
        gate.complete(Unit)
        assertEquals(UpdateDownloadStatus.Ready, controller.state.value.status)
    }

    @Test
    fun failedDownloadCanBeStartedAgain() = runBlocking {
        var attempt = 0
        val controller = controller { _, directory, onProgress ->
            attempt += 1
            if (attempt == 1) throw IOException("boom")
            onProgress(50)
            File(directory, "app.apk").apply {
                parentFile?.mkdirs()
                writeText("apk")
            }
        }

        controller.start(context, update)
        assertEquals(UpdateDownloadStatus.Failed, controller.state.value.status)

        controller.start(context, update)
        assertEquals(UpdateDownloadStatus.Ready, controller.state.value.status)
        assertEquals(2, attempt)
    }
}
