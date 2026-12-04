package app.lavender.wishbook.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.lavender.wishbook.MainActivity
import app.lavender.wishbook.R

/**
 * 登录期间的前台服务，只负责挂一条通知。
 *
 * 安卓 12+ 会冻结退到后台的 App（与省电模式无关）。被冻结时本机回调端口仍能建立 TCP 连接，
 * 但没人处理，浏览器就一直转圈。挂着前台服务的进程不会被冻结。
 */
class LoginKeepAlive : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "ChatGPT 登录", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("正在等待 ChatGPT 登录")
            .setContentText("在浏览器里授权后，点这里回到心愿簿")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, 1, n,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "login"

        fun start(c: Context) {
            runCatching { c.startForegroundService(Intent(c, LoginKeepAlive::class.java)) }
        }

        fun stop(c: Context) {
            runCatching { c.stopService(Intent(c, LoginKeepAlive::class.java)) }
        }
    }
}
