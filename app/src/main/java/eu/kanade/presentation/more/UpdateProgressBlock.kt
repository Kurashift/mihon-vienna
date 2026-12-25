package eu.kanade.presentation.more

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.updater.AppUpdateProgress
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Renders the in-app update download/install state inside [UpdateBottomSheet].
 */
@Composable
internal fun UpdateProgressBlock(progress: AppUpdateProgress, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier = modifier.fillMaxWidth()) {
        when (progress) {
            is AppUpdateProgress.Downloading -> {
                if (progress.total > 0) {
                    LinearProgressIndicator(
                        progress = { (progress.downloaded.toFloat() / progress.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (progress.total > 0) {
                        stringResource(
                            MR.strings.update_download_progress,
                            Formatter.formatShortFileSize(context, progress.downloaded),
                            Formatter.formatShortFileSize(context, progress.total),
                        )
                    } else {
                        Formatter.formatShortFileSize(context, progress.downloaded)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AppUpdateProgress.Verifying -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(MR.strings.update_download_verifying),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AppUpdateProgress.NeedsPermission -> {
                Text(
                    text = stringResource(MR.strings.update_install_permission),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AppUpdateProgress.Downgrade -> {
                Text(
                    text = stringResource(
                        MR.strings.update_install_downgrade,
                        progress.incoming,
                        progress.installed,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AppUpdateProgress.Failed -> {
                Text(
                    text = stringResource(MR.strings.update_download_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            AppUpdateProgress.Installing, AppUpdateProgress.Ready -> Unit
        }
    }
}

/** True while bytes are still moving, which is the only time the primary action is "cancel". */
internal fun AppUpdateProgress?.isBusy(): Boolean =
    this is AppUpdateProgress.Downloading || this is AppUpdateProgress.Verifying

/**
 * Label for the button that starts, retries or finishes the install, or null when there is no
 * action to offer: a download in flight (the button is 停止下载 then) and a package older than the
 * installed build (Android cannot install it).
 */
@Composable
internal fun updatePrimaryLabel(progress: AppUpdateProgress?): String? = when (progress) {
    null -> stringResource(MR.strings.update_available_update)
    is AppUpdateProgress.Failed -> stringResource(MR.strings.action_retry)
    AppUpdateProgress.Ready -> stringResource(MR.strings.action_install)
    AppUpdateProgress.NeedsPermission -> stringResource(MR.strings.update_install_grant)
    AppUpdateProgress.Installing -> stringResource(MR.strings.action_install)
    is AppUpdateProgress.Downloading,
    AppUpdateProgress.Verifying,
    is AppUpdateProgress.Downgrade,
    -> null
}
