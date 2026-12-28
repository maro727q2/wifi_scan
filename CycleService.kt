
package com.example.wifiscancycle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class CycleService : Service() {
    companion object {
        const val ACTION_START = "com.example.wifiscancycle.START"
        const val ACTION_STOP = "com.example.wifiscancycle.STOP"
        const val EXTRA_OFF_SECONDS = "off_seconds"
        const val EXTRA_ON_SECONDS = "on_seconds"
        private const val CHANNEL_ID = "wifi_scan_cycle"
        private const val NOTIFICATION_ID = 71
    }

    private var executor: ScheduledExecutorService? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val running = AtomicBoolean(false)
    private var isScanOn = true
    private var offSeconds = 30L
    private var onSeconds = 30L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                offSeconds = intent.getLongExtra(EXTRA_OFF_SECONDS, 30)
                onSeconds = intent.getLongExtra(EXTRA_ON_SECONDS, 30)
                startCycle()
            }
            ACTION_STOP -> stopCycle()
        }
        return START_STICKY
    }

    private fun startCycle() {
        if (!Shizuku.pingBinder() ||
            Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return
        }

        stopCycleInternal()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("자동 전환 시작 · OFF 대기"))

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "WiFiScanCycle:Cycle"
        ).also {
            it.acquire()
        }

        running.set(true)
        executor = Executors.newSingleThreadScheduledExecutor()

        applyScanSetting(false)
        isScanOn = false
        scheduleNext(offSeconds)
    }

    private fun scheduleNext(delaySeconds: Long) {
        executor?.schedule({
            if (!running.get()) return@schedule

            if (!Shizuku.pingBinder() ||
                Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                stopCycleInternal()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@schedule
            }

            val nextOn = !isScanOn
            val ok = applyScanSetting(nextOn)

            if (!ok) {
                stopCycleInternal()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@schedule
            }

            isScanOn = nextOn
            val nextDelay = if (isScanOn) onSeconds else offSeconds

            updateNotification(
                if (isScanOn) "Wi-Fi 스캔 ON · ${onSeconds}초 대기"
                else "Wi-Fi 스캔 OFF · ${offSeconds}초 대기"
            )

            scheduleNext(nextDelay)
        }, delaySeconds, TimeUnit.SECONDS)
    }

    private fun applyScanSetting(enabled: Boolean): Boolean {
        return try {
            val value = if (enabled) "1" else "0"

            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )

            method.isAccessible = true

            val process = method.invoke(
                null,
                arrayOf("sh", "-c", "settings put global wifi_scan_always_enabled $value"),
                null,
                null
            ) as java.lang.Process

            process.waitFor() == 0
        } catch (e: Throwable) {
            false
        }
    }

    private fun stopCycle() {
        stopCycleInternal()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopCycleInternal() {
        running.set(false)
        executor?.shutdownNow()
        executor = null

        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Exception) {
        }

        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Wi-Fi Scan Cycle",
                NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }

        return builder.setContentTitle("Wi-Fi Scan Cycle")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, notification(text))
    }

    override fun onDestroy() {
        stopCycleInternal()
        super.onDestroy()
    }
}
