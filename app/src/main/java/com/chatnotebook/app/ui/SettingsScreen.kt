package com.chatnotebook.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.BuildConfig
import com.chatnotebook.app.R
import com.chatnotebook.app.data.ChatRepository
import com.chatnotebook.app.data.PersistentChatRepository
import com.chatnotebook.app.reminder.ReminderLockScreenController
import com.chatnotebook.app.reminder.ReminderLockScreenNotifications
import com.chatnotebook.app.reminder.ReminderLockScreenSettings
import kotlinx.coroutines.launch

/** 局域网同步入口开关；无云端身份时面板会提示先创建或导入身份。 */
private const val LanSyncEntryEnabled = true

/** 官网地址；调整时只需修改此处。 */
private const val OFFICIAL_WEBSITE_URL = "https://37nn04uxqae1lhiefyj.traesite.cn/"

@Composable
fun SettingsRoute(repository: ChatRepository, onBack: () -> Unit, onPickDirectory: () -> Unit) {
    val context = LocalContext.current
    val lockScreenSettings = remember { ReminderLockScreenSettings(context) }
    val scope = rememberCoroutineScope()
    var lockScreenEnabled by remember { mutableStateOf(lockScreenSettings.enabled()) }
    SettingsScreen(
        cloudContent = {
            (repository as? PersistentChatRepository)?.let { CloudSyncPanel(it.cloudSync) }
        },
        syncContent = {
            if (LanSyncEntryEnabled) {
                (repository as? PersistentChatRepository)?.let { LanSyncPanel(it.lanSync) }
            }
        },
        storageContent = { StorageSection(onPickDirectory) },
        lockScreenContent = {
            LockScreenSection(lockScreenEnabled) { enabled ->
                lockScreenEnabled = enabled
                lockScreenSettings.setEnabled(enabled)
                scope.launch { ReminderLockScreenController.sync(context) }
                if (enabled && !ReminderLockScreenNotifications.available(context)) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.reminder_lockscreen_notifications_off),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        },
        updateContent = { UpdatePanel() },
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    cloudContent: @Composable () -> Unit = {},
    syncContent: @Composable () -> Unit = {},
    storageContent: @Composable () -> Unit = {},
    lockScreenContent: @Composable () -> Unit = {},
    updateContent: @Composable () -> Unit = {},
    onBack: () -> Unit = {},
) {
    var legalDocument by remember { mutableStateOf<LegalDocument?>(null) }
    val viewing = legalDocument
    val context = LocalContext.current
    BackHandler(enabled = viewing != null) { legalDocument = null }
    if (viewing != null) {
        LegalDocumentScreen(viewing) { legalDocument = null }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back")) {
                        Text("←", style = MaterialTheme.typography.titleLarge)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
        ) {
            // 有可更新版本时置顶展示，无更新时该内容不渲染。
            updateContent()
            cloudContent()
            syncContent()
            storageContent()
            lockScreenContent()
            AboutSection(
                onOpenPrivacy = { legalDocument = LegalDocument.PrivacyPolicy },
                onOpenAgreement = { legalDocument = LegalDocument.UserAgreement },
                onOpenWebsite = { openOfficialWebsite(context) },
            )
        }
    }
}

@Composable
internal fun StorageSection(onPickDirectory: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.settings_directory_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_directory_hint))
            TextButton(onClick = onPickDirectory, modifier = Modifier.testTag("pick_directory")) {
                Text(stringResource(R.string.settings_change_directory))
            }
        }
    }
}

/** 锁屏常驻提醒开关：默认开启，关闭后立即移除常驻展示。 */
@Composable
internal fun LockScreenSection(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("lockscreen_section"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle(!enabled) }
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.settings_lockscreen_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(stringResource(R.string.settings_lockscreen_hint))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("lockscreen_switch"),
            )
        }
    }
}

@Composable
private fun AboutSection(
    onOpenPrivacy: () -> Unit,
    onOpenAgreement: () -> Unit,
    onOpenWebsite: () -> Unit,
) {
    val icpNumber = stringResource(R.string.app_icp_number)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp, bottom = 24.dp)
            .testTag("about_section"),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.wechat_qr),
                    contentDescription = stringResource(R.string.wechat_qr),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(132.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .testTag("about_wechat_qr"),
                )
                Spacer(modifier = Modifier.width(20.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(R.string.settings_author),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(R.string.settings_email),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (icpNumber.isNotBlank()) {
                        Text(
                            stringResource(R.string.settings_icp, icpNumber),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            Row(modifier = Modifier.padding(top = 8.dp)) {
                TextButton(
                    onClick = onOpenPrivacy,
                    modifier = Modifier.testTag("about_privacy"),
                ) {
                    Text(stringResource(R.string.legal_privacy_policy_title))
                }
                TextButton(
                    onClick = onOpenAgreement,
                    modifier = Modifier.testTag("about_agreement"),
                ) {
                    Text(stringResource(R.string.legal_user_agreement_title))
                }
                TextButton(
                    onClick = onOpenWebsite,
                    modifier = Modifier.testTag("about_website"),
                ) {
                    Text(stringResource(R.string.settings_official_site))
                }
            }
        }
    }
}

/** 优先交给系统默认浏览器，避免落到不支持下载的内嵌浏览器。 */
private fun openOfficialWebsite(context: Context) {
    val uri = Uri.parse(OFFICIAL_WEBSITE_URL)
    val defaultBrowser = runCatching {
        context.packageManager.resolveActivity(
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
    }.getOrNull()
    val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!defaultBrowser.isNullOrBlank()) setPackage(defaultBrowser)
    }
    val opened = runCatching { context.startActivity(browserIntent) }.isSuccess ||
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    if (!opened) {
        Toast.makeText(context, context.getString(R.string.settings_official_failed), Toast.LENGTH_SHORT).show()
    }
}