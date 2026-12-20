package eu.kanade.tachiyomi.data.mienna

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.main.MainActivity
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * 手机主库局域网共享前台保活服务：防止切后台或锁屏后被系统杀掉连接。
 */
class MiennaLanShareService : Service() {

    private val server: MiennaLanServer by lazy { Injekt.get() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            server.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val state = server.start()
        if (!state.running) {
            stopSelf()
            return START_NOT_STICKY
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MiennaLanShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_MIENNA_LAN_SHARE)
            .setSmallIcon(R.drawable.ic_mihon)
            .setContentTitle(stringResource(MR.strings.mienna_share_notification_title))
            .setContentText(state.baseUrl)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(
                0,
                stringResource(MR.strings.action_stop),
                stopIntent,
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                Notifications.ID_MIENNA_LAN_SHARE,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(Notifications.ID_MIENNA_LAN_SHARE, notification)
        }

        return START_STICKY
    }

    override fun onDestroy() {
        server.stop()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "eu.kanade.tachiyomi.MIENNA_LAN_SHARE_START"
        private const val ACTION_STOP = "eu.kanade.tachiyomi.MIENNA_LAN_SHARE_STOP"

        fun start(context: Context) {
            val intent = Intent(context, MiennaLanShareService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, MiennaLanShareService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
