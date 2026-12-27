package com.elvyn.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the app working while a model transfer runs and nothing of it is on screen (ADR-031).
 *
 * Android 14 and later have a kind of job for downloads that a user started: it has no time limit, and Android starts it
 * again after a lost connection or a killed process. Older versions, and imports of local files, use a foreground
 * service. Neither opens a connection itself: that stays with OfflineNetworkGate.
 */
class AndroidTransferKeeper(private val context: Context) : TransferKeeper {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    override fun keep(transfer: ModelTransfer) {
        val scheduled = transfer.isDownload && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && scheduleJob()
        // Without either, the transfer still runs for as long as Android lets the app run.
        if (!scheduled) startService(transfer.isDownload)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleJob(): Boolean = try {
        // Scheduling the same job again would stop the one that runs.
        DownloadJobService.isRunning || (scheduler.schedule(
            jobInfo(JOB_ID)
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build(),
        ) == JobScheduler.RESULT_SUCCESS).also { if (it) scheduler.schedule(spareJob()) }
    } catch (_: RuntimeException) {
        false
    }

    /**
     * After the process of a running job was killed, Android 14 keeps the job as ready but does not start it again. This
     * ordinary job looks now and then. It ends at once while the other one runs, and otherwise does its work, for the ten
     * minutes or so that Android gives it each time.
     */
    private fun spareJob() = jobInfo(SPARE_JOB_ID)
        .setMinimumLatency(LOOK_AFTER_MS)
        .setBackoffCriteria(LOOK_AFTER_MS, JobInfo.BACKOFF_POLICY_LINEAR)
        .build()

    private fun jobInfo(id: Int) = JobInfo.Builder(id, ComponentName(context, DownloadJobService::class.java))

    private fun startService(isDownload: Boolean) {
        try {
            context.startForegroundService(Intent(context, TransferService::class.java).putExtra(TransferService.RESTART, isDownload))
        } catch (_: RuntimeException) {
            // Android 12 and later refuse this while the app is not visible.
        }
    }

    override fun release() {
        // The service sees for itself that nothing is left. Stopping it before its first line ran would end the app.
        scheduler.cancel(JOB_ID)
        scheduler.cancel(SPARE_JOB_ID)
    }

    companion object {
        const val JOB_ID = 1
        const val SPARE_JOB_ID = 2
        private const val LOOK_AFTER_MS = 60_000L
    }
}

/** For downloads on Android 14 and later: the job the user started, and the one that steps in for it. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class DownloadJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val work = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId == AndroidTransferKeeper.SPARE_JOB_ID) {
            // Gone when the download is over, and when the user stopped the app in the list of active apps.
            if (getSystemService(JobScheduler::class.java).getPendingJob(AndroidTransferKeeper.JOB_ID) == null) return false
            if (isRunning || getSystemService(ConnectivityManager::class.java).activeNetwork == null) {
                jobFinished(params, true)
                return true
            }
        } else {
            isRunning = true
            show(params, null)
        }
        work[params.jobId] = scope.launch {
            // Android may have started a new process only for this.
            val transfers = elvyn.awaitContainer()?.transfers
            transfers?.resume()
            transfers?.untilStopped { show(params, it) }
            ended(params)
            // A paused download is tried again by Android after a while.
            jobFinished(params, transfers?.state?.value != null)
        }
        return true
    }

    private fun show(params: JobParameters, transfer: ModelTransfer?) = setNotification(
        params, TransferNotifications.RUNNING_ID, TransferNotifications(this).running(transfer), JOB_END_NOTIFICATION_POLICY_REMOVE,
    )

    private fun ended(params: JobParameters) {
        work.remove(params.jobId)
        if (params.jobId == AndroidTransferKeeper.JOB_ID) isRunning = false
    }

    /** From Wi-Fi to mobile data, for example. The connection breaks, and the download continues on a new one. */
    override fun onNetworkChanged(params: JobParameters) = Unit

    override fun onStopJob(params: JobParameters): Boolean {
        work[params.jobId]?.cancel()
        ended(params)
        if (params.stopReason == JobParameters.STOP_REASON_CANCELLED_BY_APP) return false
        if (work.isEmpty()) {
            val connectionLost = params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY
            elvyn.container?.transfers?.pauseForSystem(connectionLost)
        }
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Whether the job that the user started runs now. */
        @Volatile
        var isRunning = false
            private set
    }
}

/** For downloads before Android 14 and for imports of local files. */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "elvyn:transfer").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notes = TransferNotifications(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(TransferNotifications.RUNNING_ID, notes.running(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(TransferNotifications.RUNNING_ID, notes.running(null))
            }
        } catch (_: RuntimeException) {
            // Refused after a restart in the background. The download goes on when the app is opened.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        watching?.cancel()
        watching = scope.launch {
            val transfers = elvyn.awaitContainer()?.transfers
            transfers?.resume()
            transfers?.untilStopped { transfer ->
                // Waiting for a connection can take hours and needs no processor.
                if (transfer.phase == ModelTransfer.Phase.RUNNING) wakeLock.acquire(WAKE_LIMIT_MS) else wakeLock.release()
                getSystemService(NotificationManager::class.java).notify(TransferNotifications.RUNNING_ID, notes.running(transfer))
            }
            stopSelf(startId)
        }
        return if (intent == null || intent.getBooleanExtra(RESTART, false)) START_STICKY else START_NOT_STICKY
    }

    /** Android 15 and later allow six hours. The service must then stop at once. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    companion object {
        const val RESTART = "restart"
        private const val WAKE_LIMIT_MS = 10 * 60 * 1000L
    }
}

/** The Cancel button of the notification. */
class CancelTransferReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as ElvynApplication).container?.transfers?.cancel()
    }
}

private val Service.elvyn get() = application as ElvynApplication

private suspend fun ElvynApplication.awaitContainer(): ElvynContainer? =
    (containerState.first { it !is ContainerInitState.Initializing } as? ContainerInitState.Ready)?.container

/** Returns when nothing runs any more. Every two seconds is enough for a notification. */
private suspend fun ModelTransfers.untilStopped(show: (ModelTransfer) -> Unit) {
    while (true) {
        val now = state.value
        if (now == null || now.phase == ModelTransfer.Phase.PAUSED) return
        show(now)
        delay(2_000L)
        state.first { it != now }
    }
}

/** Returns at once when the phone is connected, or as soon as it is. */
suspend fun awaitConnection(context: Context) {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val connected = CompletableDeferred<Unit>()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            connected.complete(Unit)
        }
    }
    manager.registerDefaultNetworkCallback(callback)
    try {
        connected.await()
    } finally {
        manager.unregisterNetworkCallback(callback)
    }
}

class TransferNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java).apply {
        createNotificationChannel(NotificationChannel(CHANNEL, "Model downloads", NotificationManager.IMPORTANCE_LOW))
    }

    /** The name of the model stays off a locked screen. */
    fun running(transfer: ModelTransfer?): Notification {
        val progress = transfer?.progress
        val percent = progress?.takeIf { it.totalBytes > 0L }?.let { (it.bytesTransferred * 100 / it.totalBytes).toInt() }
        val general = if (transfer?.isDownload == false) "Importing a model" else "Downloading a model"
        val text = when {
            progress == null || percent == null -> null
            progress.phase == "VERIFYING_HASH" -> "Checking the file, $percent%"
            else -> "${progress.bytesTransferred / MIB} of ${progress.totalBytes / MIB} MiB"
        }
        fun base(title: String) = builder().setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setOngoing(true).setProgress(100, percent ?: 0, percent == null)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
        return base(transfer?.label ?: general)
            .setContentText(text)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(base(general).build())
            .addAction(Notification.Action.Builder(null, "Cancel", cancelIntent()).build())
            .build()
    }

    /** Only for someone who is not looking at the app, where the same words are on screen. */
    fun finished(outcome: TransferOutcome) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val general = if (outcome.isError) "Adding a model stopped" else "A model was added"
        manager.notify(
            FINISHED_ID,
            builder().setContentTitle(general).setContentText(outcome.message).setStyle(Notification.BigTextStyle().bigText(outcome.message))
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(builder().setContentTitle(general).build())
                .build(),
        )
    }

    private fun builder() = Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentIntent(
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .setOnlyAlertOnce(true)

    private fun cancelIntent() = PendingIntent.getBroadcast(
        context, 0, Intent(context, CancelTransferReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val RUNNING_ID = 1
        const val FINISHED_ID = 2
        private const val CHANNEL = "model_transfers"
        private const val MIB = 1024L * 1024L
    }
}
