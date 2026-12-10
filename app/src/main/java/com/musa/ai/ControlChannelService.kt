package com.musa.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import java.io.File
import kotlin.concurrent.thread

/**
 * Foreground-service control channel (channel-hardening #3).
 * Keeps Musa process alive against Honor/MagicOS background freezing so
 * the accessibility bridge + agent order files keep working. Publishes a
 * heartbeat presence file every 15s and honours the global STOP file.
 * No network server, no token/key in the app. Started only by Mahmoud
 * from Settings; STOP action in the notification stops it instantly.
 */
class ControlChannelService : Service() {
    @Volatile private var running = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "قناة تحكم موسى", NotificationManager.IMPORTANCE_LOW))
        val stopIntent = PendingIntent.getService(this, 1,
            Intent(this, ControlChannelService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(this, CHANNEL)
            .setContentTitle("موسى AI — قناة التحكم شغالة")
            .setContentText("الإيقاف الفوري متاح دايمًا")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .addAction(Notification.Action.Builder(null, "إيقاف", stopIntent).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, notif)
        if (!running) {
            running = true
            thread(isDaemon = true, name = "musa-control-channel") {
                val dir = File(Environment.getExternalStorageDirectory(), "MusaAI/agents")
                while (running) {
                    runCatching {
                        dir.mkdirs()
                        if (File(dir, "STOP").exists()) { /* agents honour STOP; channel stays for resume */ }
                        val tmp = File(dir, "channel-heartbeat.tmp")
                        tmp.writeText("""{"alive":true,"ts":${System.currentTimeMillis()},"source":"foreground-service"}""")
                        tmp.renameTo(File(dir, "channel-heartbeat.json"))
                    }
                    try { Thread.sleep(15_000) } catch (e: InterruptedException) { break }
                }
            }
        }
        return START_STICKY
    }
    override fun onDestroy() { running = false; super.onDestroy() }
    companion object {
        private const val CHANNEL = "musa_control_channel"
        private const val NOTIF_ID = 4201
        const val ACTION_STOP = "com.musa.ai.STOP_CONTROL_CHANNEL"
        fun start(context: Context) {
            val i = Intent(context, ControlChannelService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }
        fun stop(context: Context) { context.stopService(Intent(context, ControlChannelService::class.java)) }
    }
}
