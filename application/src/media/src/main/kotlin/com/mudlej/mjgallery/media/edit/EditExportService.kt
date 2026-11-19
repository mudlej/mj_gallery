package com.mudlej.mjgallery.media.edit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import com.mudlej.mjgallery.media.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal object EditExports {
    class Running(val job: Job, val progress: StateFlow<Int?>)

    private val current = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = current.asStateFlow()

    fun begin(context: Context, job: Job, progress: StateFlow<Int?>): Running {
        val running = Running(job, progress)
        current.value = running
        try {
            context.startForegroundService(Intent(context, EditExportService::class.java))
        } catch (_: IllegalStateException) {
        } catch (_: SecurityException) {
        }
        return running
    }

    fun end(running: Running) {
        current.compareAndSet(running, null)
    }

    fun cancel() {
        current.value?.job?.cancel()
    }
}

internal class EditExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) EditExports.cancel()
        if (!foreground(EditExports.running.value?.progress?.value)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                EditExports.running.collectLatest { running ->
                    if (running == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        running.progress.collect { foreground(it) }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        EditExports.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun foreground(progress: Int?): Boolean = try {
        val notification = notification(progress)
        when {
            Build.VERSION.SDK_INT >= 35 -> startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= 34 -> startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(ID, notification)
        }
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun notification(progress: Int?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.media_edit_export_channel),
                NotificationManager.IMPORTANCE_LOW))
        }
        val cancel = PendingIntent.getService(this, 0, Intent(this, EditExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.media_edit_export)
            .setContentTitle(getString(R.string.media_edit_export_title))
            .apply { if (progress != null) setContentText(getString(R.string.media_edit_export_progress, progress)) }
            .setProgress(100, progress ?: 0, progress == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.media_edit_export),
                getString(R.string.media_edit_export_cancel), cancel).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "media_edit_export"
        private const val ID = 0x6d6a5645
        const val ACTION_CANCEL = "com.mudlej.mjgallery.media.edit.CANCEL_EXPORT"
    }
}
