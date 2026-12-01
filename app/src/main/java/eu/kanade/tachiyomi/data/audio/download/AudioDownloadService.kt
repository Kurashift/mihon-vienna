package eu.kanade.tachiyomi.data.audio.download

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.NetworkState
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.networkStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Foreground service keeping ASMR downloads alive across screen lock and app switches.
 *
 * Mirrors [eu.kanade.tachiyomi.data.updater.AppUpdateDownloadService] by running as an explicit
 * `dataSync` foreground service independent of the manga `DownloadJob` WorkManager worker, so
 * manga and ASMR queues never cancel or block each other.
 */
class AudioDownloadService : Service() {

    private val manager: AudioDownloadManager by lazy { Injekt.get() }
    private val basePreferences: BasePreferences by lazy { Injekt.get() }
    private val notifier: AudioDownloadNotifier by lazy { AudioDownloadNotifier(this) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var networkJob: Job? = null
    private var lastNotifiedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat(notifier.buildProgressNotification(manager.queueState.value))

        if (!checkNetworkNow()) {
            finishForeground(showPausedIfRemaining = true)
            return START_NOT_STICKY
        }

        ensureMonitorsStarted()
        return START_NOT_STICKY
    }

    private fun checkNetworkNow(): Boolean {
        val state = activeNetworkState()
        val requireWifi = basePreferences.audioDownloadOnlyOverWifi.get()
        return handleNetworkState(state, requireWifi)
    }

    private fun handleNetworkState(state: NetworkState, requireWifi: Boolean): Boolean {
        if (!state.isOnline) {
            manager.pauseAll(AudioDownloadPauseReason.NO_NETWORK)
            return false
        }
        if (requireWifi && !state.isWifi) {
            manager.pauseAll(AudioDownloadPauseReason.WIFI_REQUIRED)
            return false
        }
        return true
    }

    private fun ensureMonitorsStarted() {
        if (networkJob?.isActive != true) {
            networkJob = scope.launch {
                combine(
                    networkStateFlow(),
                    basePreferences.audioDownloadOnlyOverWifi.changes(),
                ) { state, requireWifi -> state to requireWifi }
                    .collect { (state, requireWifi) ->
                        if (manager.isRunning.value) {
                            handleNetworkState(state, requireWifi)
                        }
                    }
            }
        }

        if (monitorJob?.isActive != true) {
            monitorJob = scope.launch {
                combine(
                    manager.queueState,
                    manager.isRunning,
                    manager.pauseReason,
                ) { tasks, running, reason -> Triple(tasks, running, reason) }
                    .collect { (tasks, running, reason) ->
                        if (running && tasks.any { it.isActive }) {
                            val now = System.currentTimeMillis()
                            if (now - lastNotifiedAt >= NOTIFICATION_THROTTLE_MS) {
                                lastNotifiedAt = now
                                notifyProgress(notifier.buildProgressNotification(tasks))
                            }
                        } else {
                            // Brief grace delay avoids tearing down the service between consecutive
                            // enqueue calls or immediately after a task starts.
                            delay(STOP_GRACE_MS)
                            if (!manager.isRunning.value) {
                                val remaining = manager.queueState.value
                                val failed = remaining.firstOrNull { it.status == AudioDownloadStatus.FAILED }
                                if (failed != null && remaining.none { it.isActive } &&
                                    manager.pauseReason.value == null
                                ) {
                                    notifier.showError(failed.errorMessage.orEmpty())
                                }
                                finishForeground(
                                    showPausedIfRemaining = remaining.any { it.status == AudioDownloadStatus.PAUSED } ||
                                        reason != null,
                                )
                            }
                        }
                    }
            }
        }
    }

    private fun finishForeground(showPausedIfRemaining: Boolean) {
        val remaining = manager.queueState.value
        val reason = manager.pauseReason.value
        stopForegroundCompat()
        if (showPausedIfRemaining && remaining.isNotEmpty()) {
            notifier.showPaused(remaining.size, reason)
        } else {
            notifier.dismissProgress()
        }
        stopSelf()
    }

    private fun notifyProgress(notification: Notification) {
        runCatching {
            NotificationManagerCompat.from(this).notify(Notifications.ID_AUDIO_DOWNLOAD_PROGRESS, notification)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                Notifications.ID_AUDIO_DOWNLOAD_PROGRESS,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(Notifications.ID_AUDIO_DOWNLOAD_PROGRESS, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(false)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_THROTTLE_MS = 400L
        private const val STOP_GRACE_MS = 300L

        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, AudioDownloadService::class.java))
            }.onFailure {
                logcat(LogPriority.WARN, it) { "Failed to start AudioDownloadService" }
            }
        }
    }
}
