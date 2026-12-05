package com.chatnotebook.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.chatnotebook.app.BuildConfig
import com.chatnotebook.app.R
import com.chatnotebook.app.update.AppUpdate
import com.chatnotebook.app.update.AppUpdater
import com.chatnotebook.app.update.UpdateCheck
import com.chatnotebook.app.update.UpdateDownloadStatus
import com.chatnotebook.app.update.UpdateDownloads
import java.io.File

/**
 * 设置页的更新入口：进入设置时静默检查 GitHub 与 Gitee 的最新版本，
 * 只有至少一端可访问且存在新版本时才显示“点击更新”。
 * 下载由 [UpdateDownloads] 在进程内持有，退出设置页后继续，再次进入时恢复进度。
 */
@Composable
internal fun UpdatePanel(
    checker: suspend () -> AppUpdate? = { AppUpdater().latest(BuildConfig.VERSION_NAME) },
) {
    val context = LocalContext.current
    var update by remember { mutableStateOf<AppUpdate?>(null) }
    val download by UpdateDownloads.controller.state.collectAsState()

    // 优先复用前台检查结果；还没有结果时进入设置页兜底检查，并回写共享状态让侧边栏红点同步出现。
    LaunchedEffect(Unit) {
        val cached = UpdateCheck.available.value
        if (cached != null) {
            update = cached
        } else {
            val found = checker()
            update = found
            UpdateCheck.publish(found)
        }
    }

    val downloading = download.status == UpdateDownloadStatus.Downloading
    val ready = download.status == UpdateDownloadStatus.Ready && download.file?.isFile == true
    // 下载进行中或已完成时优先展示该版本，避免此时检查失败或出现更新版本导致任务“消失”。
    val available = download.update.takeIf { downloading || ready } ?: update ?: return
    val downloadReady = ready && download.update?.version == available.version
    // 只有亲眼看到下载过程才在完成后自动安装；重新进入设置时改为显示“安装更新”。
    var observedDownloading by remember(available.version) { mutableStateOf(false) }
    var installLaunched by remember(available.version) { mutableStateOf(false) }

    LaunchedEffect(download.status, available.version) {
        if (download.status == UpdateDownloadStatus.Downloading) observedDownloading = true
        val file = download.file
        if (downloadReady && observedDownloading && !installLaunched && file != null) {
            installLaunched = true
            installApk(context, file)
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp)
            .testTag("update_section"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.update_available, available.version),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.update_hint), style = MaterialTheme.typography.bodySmall)
            TextButton(
                onClick = {
                    val file = download.file
                    if (downloadReady && file != null) {
                        installApk(context, file)
                    } else {
                        UpdateDownloads.controller.start(context, available)
                    }
                },
                enabled = !downloading,
                modifier = Modifier.testTag("update_install"),
            ) {
                Text(
                    when {
                        downloading -> stringResource(R.string.update_downloading, download.progress)
                        downloadReady -> stringResource(R.string.update_install_action)
                        else -> stringResource(R.string.update_action)
                    },
                )
            }
        }
    }
}

private fun installApk(context: Context, apk: File) {
    if (!context.packageManager.canRequestPackageInstalls()) {
        Toast.makeText(context, R.string.update_install_permission, Toast.LENGTH_LONG).show()
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.message-share", apk)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
        .onFailure { Toast.makeText(context, R.string.update_install_failed, Toast.LENGTH_SHORT).show() }
}
