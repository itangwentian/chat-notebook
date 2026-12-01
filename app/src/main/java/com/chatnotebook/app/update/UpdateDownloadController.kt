package com.chatnotebook.app.update

import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class UpdateDownloadStatus { Idle, Downloading, Ready, Failed }

/** 更新下载状态；下载任务由进程级协程持有，退出设置页不会取消。 */
internal data class UpdateDownloadState(
    val update: AppUpdate? = null,
    val progress: Int = 0,
    val status: UpdateDownloadStatus = UpdateDownloadStatus.Idle,
    val file: File? = null,
)

internal class UpdateDownloadController(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val downloader: suspend (AppUpdate, File, (Int) -> Unit) -> File =
        { update, directory, onProgress -> AppUpdater().download(update, directory, onProgress) },
) {
    private val _state = MutableStateFlow(UpdateDownloadState())
    val state: StateFlow<UpdateDownloadState> = _state.asStateFlow()

    /** 同一版本正在下载或已下载完成时直接复用，重复点击不会重新开始。 */
    fun start(context: Context, update: AppUpdate) {
        val current = _state.value
        if (current.update?.version == update.version &&
            (current.status == UpdateDownloadStatus.Downloading || current.status == UpdateDownloadStatus.Ready)
        ) {
            return
        }
        val cache = File(context.applicationContext.cacheDir, "updates")
        _state.value = UpdateDownloadState(update = update, status = UpdateDownloadStatus.Downloading)
        scope.launch {
            val result = runCatching {
                downloader(update, cache) { progress ->
                    _state.update { state ->
                        if (state.update?.version == update.version &&
                            state.status == UpdateDownloadStatus.Downloading
                        ) {
                            state.copy(progress = progress)
                        } else {
                            state
                        }
                    }
                }
            }
            _state.update { state ->
                if (state.update?.version != update.version) return@update state
                result.fold(
                    onSuccess = { file ->
                        UpdateDownloadState(update, 100, UpdateDownloadStatus.Ready, file)
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        state.copy(status = UpdateDownloadStatus.Failed)
                    },
                )
            }
        }
    }
}

/** 进程内共享的下载器，保证离开设置页后任务与进度仍然有效。 */
internal object UpdateDownloads {
    val controller = UpdateDownloadController()
}
