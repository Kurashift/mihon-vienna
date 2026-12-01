package eu.kanade.tachiyomi.data.audio.download

import android.app.Notification
import android.content.Context
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.injectLazy

internal class AudioDownloadNotifier(private val context: Context) {

    private val securityPreferences: SecurityPreferences by injectLazy()

    fun buildProgressNotification(tasks: List<AudioDownloadTask>): Notification {
        val active = tasks.filter { it.isActive }
        val downloading = active.filter { it.status == AudioDownloadStatus.DOWNLOADING }
        val hideContent = securityPreferences.hideNotificationContent.get()

        val title = when {
            hideContent || downloading.isEmpty() ->
                context.stringResource(MR.strings.audio_download_notifier_title)
            downloading.size == 1 -> downloading.first().work.title.ifBlank {
                context.stringResource(MR.strings.audio_download_notifier_title)
            }
            else -> context.stringResource(MR.strings.audio_download_notifier_title)
        }

        val currentTrack = downloading.firstOrNull()
        val contentText = when {
            hideContent ->
                context.stringResource(MR.strings.audio_download_notifier_downloading_hidden, active.size)
            currentTrack != null -> {
                val base = context.stringResource(
                    MR.strings.audio_download_notifier_downloading,
                    currentTrack.trackTitle,
                )
                val sizeText = formatProgressSize(currentTrack)
                if (sizeText != null) "$base · $sizeText" else base
            }
            else ->
                context.stringResource(MR.strings.audio_download_notifier_downloading_hidden, active.size)
        }

        val totalBytes = downloading.sumOf { it.totalBytes.coerceAtLeast(0L) }
        val downloadedBytes = downloading.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
        val determinate = totalBytes > 0L
        val progress = if (determinate) {
            ((downloadedBytes * PROGRESS_MAX) / totalBytes).toInt().coerceIn(0, PROGRESS_MAX)
        } else {
            0
        }

        return context.notificationBuilder(Notifications.CHANNEL_AUDIO_DOWNLOADER_PROGRESS) {
            setSmallIcon(android.R.drawable.stat_sys_download)
            setContentTitle(title)
            setContentText(contentText)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setAutoCancel(false)
            setProgress(PROGRESS_MAX, progress, !determinate)
            setContentIntent(NotificationHandler.openAudioDownloadManagerPendingActivity(context))
            addAction(
                R.drawable.ic_pause_24dp,
                context.stringResource(MR.strings.action_pause),
                NotificationReceiver.pauseAudioDownloadsPendingBroadcast(context),
            )
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel_all),
                NotificationReceiver.clearAudioDownloadsPendingBroadcast(context),
            )
        }.build()
    }

    fun showPaused(remainingCount: Int, reason: AudioDownloadPauseReason?) {
        val reasonText = when (reason) {
            AudioDownloadPauseReason.WIFI_REQUIRED ->
                context.stringResource(MR.strings.audio_download_notifier_wifi_required)
            AudioDownloadPauseReason.NO_NETWORK ->
                context.stringResource(MR.strings.audio_download_notifier_no_network)
            AudioDownloadPauseReason.STORAGE_LOW ->
                context.stringResource(MR.strings.audio_download_notifier_storage_low)
            else ->
                context.stringResource(MR.strings.audio_download_notifier_paused, remainingCount)
        }

        val notification = context.notificationBuilder(Notifications.CHANNEL_AUDIO_DOWNLOADER_PROGRESS) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(context.stringResource(MR.strings.audio_download_notifier_title))
            setContentText(reasonText)
            setOngoing(false)
            setOnlyAlertOnce(true)
            setAutoCancel(false)
            setProgress(0, 0, false)
            setContentIntent(NotificationHandler.openAudioDownloadManagerPendingActivity(context))
            addAction(
                R.drawable.ic_play_arrow_24dp,
                context.stringResource(MR.strings.action_resume),
                NotificationReceiver.resumeAudioDownloadsPendingBroadcast(context),
            )
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel_all),
                NotificationReceiver.clearAudioDownloadsPendingBroadcast(context),
            )
        }.build()
        context.notify(Notifications.ID_AUDIO_DOWNLOAD_PROGRESS, notification)
    }

    fun showError(message: String) {
        val hideContent = securityPreferences.hideNotificationContent.get()
        val notification = context.notificationBuilder(Notifications.CHANNEL_AUDIO_DOWNLOADER_ERROR) {
            setSmallIcon(R.drawable.ic_warning_white_24dp)
            setContentTitle(context.stringResource(MR.strings.audio_download_notifier_failed))
            if (!hideContent && message.isNotBlank()) {
                setContentText(message)
                setStyle(NotificationCompat.BigTextStyle().bigText(message))
            }
            setAutoCancel(true)
            setContentIntent(NotificationHandler.openAudioDownloadManagerPendingActivity(context))
        }.build()
        context.notify(Notifications.ID_AUDIO_DOWNLOAD_ERROR, notification)
    }

    fun dismissProgress() {
        context.cancelNotification(Notifications.ID_AUDIO_DOWNLOAD_PROGRESS)
    }

    private fun formatProgressSize(task: AudioDownloadTask): String? {
        if (task.totalBytes <= 0L) return null
        val done = Formatter.formatShortFileSize(context, task.downloadedBytes)
        val total = Formatter.formatShortFileSize(context, task.totalBytes)
        return "$done / $total"
    }

    private companion object {
        const val PROGRESS_MAX = 1000
    }
}
