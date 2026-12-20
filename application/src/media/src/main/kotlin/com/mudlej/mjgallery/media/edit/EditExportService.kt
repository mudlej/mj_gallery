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
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal object EditExports {
    class Running(val job: Job, val progress: StateFlow<Int?>, val photo: Boolean)

    data class Activity(val export: Running? = null, val holds: Int = 0) {
        val idle: Boolean get() = export == null && holds == 0
    }

    private val current = MutableStateFlow(Activity())
    val activity: StateFlow<Activity> = current.asStateFlow()

    fun begin(context: Context, job: Job, progress: StateFlow<Int?>, photo: Boolean = false): Running {
        val running = Running(job, progress, photo)
        current.update { it.copy(export = running) }
        start(context)
        return running
    }

    fun end(running: Running) {
        current.update { if (it.export === running) it.copy(export = null) else it }
    }

    fun hold(context: Context): AutoCloseable {
        current.update { it.copy(holds = it.holds + 1) }
        start(context)
        val closed = AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) current.update { it.copy(holds = it.holds - 1) } }
    }

    fun cancel() {
        current.value.export?.job?.cancel()
    }

    private fun start(context: Context) {
        try {
            context.startService(Intent(context, EditExportService::class.java))
        } catch (_: IllegalStateException) {
        } catch (_: SecurityException) {
        }
    }
}

@Singleton
internal class AndroidEditKeepAlive @Inject constructor(@ApplicationContext private val context: Context) : EditKeepAlive {
    override fun acquire(): AutoCloseable = EditExports.hold(context)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class EditKeepAliveModule {
    @Binds abstract fun bindEditKeepAlive(keepAlive: AndroidEditKeepAlive): EditKeepAlive
}

internal class EditExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false
    private var types = candidates()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) EditExports.cancel()
        val now = EditExports.activity.value
        if (!now.idle) foreground(now.export, now.export?.progress?.value)
        if (!watching) {
            watching = true
            scope.launch {
                EditExports.activity.collectLatest { activity ->
                    if (activity.idle) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        (activity.export?.progress ?: flowOf(null)).collect { foreground(activity.export, it) }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        types = types - ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (fgsType == ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) return onTimeout(startId)
        EditExports.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun candidates(): List<Int?> = when {
        Build.VERSION.SDK_INT >= 35 -> listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        Build.VERSION.SDK_INT >= 34 -> listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        else -> listOf(null)
    }

    private fun foreground(export: EditExports.Running?, progress: Int?) {
        val notification = notification(export, progress)
        while (types.isNotEmpty()) {
            val type = types.first()
            try {
                if (type == null) startForeground(ID, notification) else startForeground(ID, notification, type)
                return
            } catch (_: IllegalStateException) {
                types = types.drop(1)
            } catch (_: SecurityException) {
                types = types.drop(1)
            }
        }
    }

    private fun notification(running: EditExports.Running?, progress: Int?): Notification {
        val export = running != null
        val title = when {
            running == null -> R.string.media_edit_keep_alive_title
            running.photo -> R.string.media_edit_export_photo_title
            else -> R.string.media_edit_export_title
        }
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL)?.name != getString(R.string.media_edit_export_channel)) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.media_edit_export_channel),
                NotificationManager.IMPORTANCE_LOW))
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        val openApp = PendingIntent.getActivity(this, 1, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.media_edit_export)
            .setContentTitle(getString(title))
            .setContentIntent(openApp)
            .apply { if (export && progress != null) setContentText(getString(R.string.media_edit_export_progress, progress)) }
            .setProgress(100, progress ?: 0, !export || progress == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .apply {
                if (export) {
                    val cancel = PendingIntent.getService(this@EditExportService, 0,
                        Intent(this@EditExportService, EditExportService::class.java).setAction(ACTION_CANCEL),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    addAction(Notification.Action.Builder(Icon.createWithResource(this@EditExportService, R.drawable.media_edit_export),
                        getString(R.string.media_edit_export_cancel), cancel).build())
                }
            }
            .build()
    }

    companion object {
        private const val CHANNEL = "media_edit_export"
        private const val ID = 0x6d6a5645
        const val ACTION_CANCEL = "com.mudlej.mjgallery.media.edit.CANCEL_EXPORT"
    }
}
