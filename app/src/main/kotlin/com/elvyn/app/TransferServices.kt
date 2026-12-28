package com.elvyn.app

import android.Manifest
import android.app.AlarmManager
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
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.elvyn.core.common.progressText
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
        DownloadJobService.JOB_ID in DownloadJobService.running || scheduler.schedule(
            DownloadJobService.job(context, DownloadJobService.JOB_ID).setUserInitiated(true).build(),
        ) == JobScheduler.RESULT_SUCCESS
    } catch (_: RuntimeException) {
        false
    }

    private fun startService(isDownload: Boolean) {
        try {
            context.startForegroundService(Intent(context, TransferService::class.java).putExtra(TransferService.RESTART, isDownload))
        } catch (_: RuntimeException) {
            // Android 12 and later refuse this while the app is not visible.
        }
    }

    override fun release() {
        // The service sees for itself that nothing is left. Stopping it before its first line ran would end the app.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        scheduler.cancel(DownloadJobService.JOB_ID)
        scheduler.cancel(DownloadJobService.SPARE_JOB_ID)
        RestartReceiver.stopLooking(context)
    }
}

/** For downloads on Android 14 and later: the job the user started, and the one that steps in for it. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class DownloadJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val work = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId == SPARE_JOB_ID && JOB_ID in running) return false
        running = running + params.jobId
        RestartReceiver.lookAgainLater(this)
        show(params, null)
        work[params.jobId] = scope.launch {
            // Android may have started a new process only for this.
            val transfers = elvyn.awaitContainer()?.transfers
            transfers?.resume()
            transfers?.untilStopped { show(params, it) }
            ended(params)
            // It is over, or it gave up for now and Android tries this job again after a while.
            RestartReceiver.stopLooking(this@DownloadJobService)
            jobFinished(params, transfers?.state?.value != null)
        }
        return true
    }

    private fun show(params: JobParameters, transfer: ModelTransfer?) = setNotification(
        params, TransferNotifications.RUNNING_ID, TransferNotifications(this).running(transfer), JOB_END_NOTIFICATION_POLICY_REMOVE,
    )

    private fun ended(params: JobParameters) {
        work.remove(params.jobId)
        running = running - params.jobId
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
        /** The job that the user started. */
        const val JOB_ID = 1

        /** An ordinary job, which Android gives ten minutes or so at a time. See [RestartReceiver]. */
        const val SPARE_JOB_ID = 2

        /** The jobs that run in this process now. */
        @Volatile
        var running = emptySet<Int>()
            private set

        fun job(context: Context, id: Int): JobInfo.Builder =
            JobInfo.Builder(id, ComponentName(context, DownloadJobService::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
    }
}

/**
 * Looks once a minute whether a download still runs.
 *
 * When the process of a job is killed, Android 14 keeps the job as ready but looks at it again only when something else
 * happens. The timer of a second job does not help: it waits for up to an hour while the screen is off. This alarm does
 * not wait, and a job that is scheduled anew is looked at right away. The user's own job cannot be scheduled from here,
 * because Android accepts it only while the app is visible.
 */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        // Gone when the download is over, and when the user stopped the app in the list of active apps.
        if (scheduler.getPendingJob(DownloadJobService.JOB_ID) == null) return
        if (DownloadJobService.running.isEmpty()) {
            scheduler.schedule(DownloadJobService.job(context, DownloadJobService.SPARE_JOB_ID).build())
            // Without a connection both jobs wait for one, and Android does look at them then.
            if (context.getSystemService(ConnectivityManager::class.java).activeNetwork == null) return
        }
        lookAgainLater(context)
    }

    companion object {
        private const val LOOK_AFTER_MS = 60_000L

        fun lookAgainLater(context: Context) = context.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + LOOK_AFTER_MS, intent(context))

        fun stopLooking(context: Context) = context.getSystemService(AlarmManager::class.java).cancel(intent(context))

        private fun intent(context: Context) =
            PendingIntent.getBroadcast(context, 0, Intent(context, RestartReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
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

internal val Service.elvyn get() = application as ElvynApplication

internal suspend fun ElvynApplication.awaitContainer(): ElvynContainer? =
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

internal fun Context.mayNotify(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** Brings the app back as it was, like a tap on its icon. */
internal fun Context.openApp(): PendingIntent = PendingIntent.getActivity(
    this,
    0,
    Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    PendingIntent.FLAG_IMMUTABLE,
)

class TransferNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java).apply {
        createNotificationChannel(NotificationChannel(CHANNEL, say(R.string.model_downloads), NotificationManager.IMPORTANCE_LOW))
    }

    /** The name of the model stays off a locked screen. */
    fun running(transfer: ModelTransfer?): Notification {
        val progress = transfer?.progress
        val percent = progress?.takeIf { it.totalBytes > 0L }?.let { (it.bytesTransferred * 100 / it.totalBytes).toInt() }
        val general = if (transfer?.isDownload == false) say(R.string.importing_a_model) else say(R.string.downloading_a_model)
        val text = when {
            progress == null || percent == null -> null
            progress.phase == "VERIFYING_HASH" -> say(R.string.checking_the_file, percent)
            progress.phase == "PREPARING" -> say(R.string.preparing)
            else -> progressText(progress.bytesTransferred, progress.totalBytes)
        }
        fun base(title: String) = builder().setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setOngoing(true).setProgress(100, percent ?: 0, percent == null)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
        return base(transfer?.label ?: general)
            .setContentText(text)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(base(general).build())
            .addAction(Notification.Action.Builder(null, say(R.string.cancel), cancelIntent()).build())
            .build()
    }

    /** Only for someone who is not looking at the app, where the same words are on screen. */
    fun finished(outcome: TransferOutcome) {
        if (!context.mayNotify()) return
        val general = if (outcome.isError) say(R.string.adding_a_model_stopped) else say(R.string.a_model_was_added)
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
        .setContentIntent(context.openApp())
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
