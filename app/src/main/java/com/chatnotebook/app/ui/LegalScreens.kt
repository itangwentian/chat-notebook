package com.chatnotebook.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.R

enum class LegalDocument(@StringRes val titleRes: Int, @RawRes val contentRes: Int) {
    PrivacyPolicy(R.string.legal_privacy_policy_title, R.raw.privacy_policy),
    UserAgreement(R.string.legal_user_agreement_title, R.raw.user_agreement),
}

/** 展示应用内嵌的隐私政策与用户协议全文。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LegalDocumentScreen(document: LegalDocument, onBack: () -> Unit) {
    val context = LocalContext.current
    val content = remember(document) {
        runCatching {
            context.resources.openRawResource(document.contentRes).bufferedReader().use { it.readText() }
        }.getOrElse { context.getString(R.string.legal_load_failed) }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(document.titleRes)) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                text = content,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("legal_content"),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 首次启动时的隐私政策同意页，未同意前不进入应用。 */
@Composable
fun PrivacyConsentScreen(onAgree: () -> Unit, onExit: () -> Unit) {
    var viewing by remember { mutableStateOf<LegalDocument?>(null) }
    val document = viewing
    BackHandler(enabled = document != null) { viewing = null }
    if (document != null) {
        LegalDocumentScreen(document) { viewing = null }
        return
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.privacy_welcome_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.privacy_intro),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(R.string.privacy_summary),
                style = MaterialTheme.typography.bodyMedium,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { viewing = LegalDocument.PrivacyPolicy },
                    modifier = Modifier.testTag("open_privacy_policy"),
                ) {
                    Text(stringResource(R.string.legal_view_privacy_policy))
                }
                TextButton(
                    onClick = { viewing = LegalDocument.UserAgreement },
                    modifier = Modifier.testTag("open_user_agreement"),
                ) {
                    Text(stringResource(R.string.legal_view_user_agreement))
                }
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onAgree,
                modifier = Modifier.fillMaxWidth().testTag("privacy_agree"),
            ) {
                Text(stringResource(R.string.privacy_agree))
            }
            TextButton(
                onClick = onExit,
                modifier = Modifier.fillMaxWidth().testTag("privacy_exit"),
            ) {
                Text(stringResource(R.string.privacy_exit))
            }
        }
    }
}
