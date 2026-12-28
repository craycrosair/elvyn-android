package com.elvyn.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.elvyn.core.common.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lets a reply finish after the user has left the app or locked the phone (ADR-033).
 *
 * Android 14 and later stop an app about ten seconds after it left the screen, and with the screen off the processor
 * sleeps too. The service starts when the app leaves the screen while a message is being answered, and ends with the
 * reply or when the app is opened again. It never starts work of its own.
 */
class ReplyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "elvyn:reply").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val replies = elvyn.container?.generationController
        val running = ReplyNotifications(this).running(isPicture = replies?.state?.value?.picture != null)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(ReplyNotifications.RUNNING_ID, running, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ReplyNotifications.RUNNING_ID, running)
            }
        } catch (e: RuntimeException) {
            Log.w("ReplyService", "Android does not let the reply go on: ${e.message}")
            // The reply still goes on for as long as Android lets the app run, and what is written is kept.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        watching?.cancel()
        watching = scope.launch {
            if (replies != null) {
                wakeLock.acquire(WAKE_LIMIT_MS)
                elvyn.announceReply(replies.awaitEndOfTurn())
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY // a reply does not survive its process, so there would be nothing to finish
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    companion object {
        /** No reply takes this long. It only keeps a mistake from draining the battery. */
        private const val WAKE_LIMIT_MS = 20 * 60 * 1000L

        /** Only while the app leaves the screen: Android 12 and later refuse it a few seconds later. */
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, ReplyService::class.java))
            } catch (e: RuntimeException) {
                Log.w("ReplyService", "Android does not let the reply go on: ${e.message}")
                // Then the reply has the time that Android gives every app that was just left.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ReplyService::class.java))
        }
    }
}

/** The Stop button of the notification. What was written stays in the chat. */
class StopReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ReplyService.stop(context) // first, so that nobody is told about an end they asked for
        (context.applicationContext as ElvynApplication).container?.generationController?.stopTurn()
    }
}

/** What to say about a reply that ended while nobody looked, or null when the user stopped it. [reply] is null when none was written. */
internal fun replyNotice(reply: ActiveGenerationSnapshot?): Pair<String, String>? = when {
    reply == null -> say(R.string.your_message_got_no_reply) to say(R.string.open_coco_pocket_ai_to_see_why)
    reply.endedAs == MessageStatus.CANCELLED -> null
    reply.endedAs == MessageStatus.COMPLETE && reply.errorMessage == null -> say(R.string.your_reply_is_ready) to say(R.string.tap_to_read_it)
    else -> say(R.string.a_reply_stopped_early) to say(R.string.what_was_written_is_in_the_chat)
}

/** Neither a question nor a reply is ever part of a notification, because other apps can be allowed to read those. */
class ReplyNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java).apply {
        createNotificationChannel(NotificationChannel(WRITING, say(R.string.replies_being_written), NotificationManager.IMPORTANCE_LOW))
        createNotificationChannel(NotificationChannel(READY, say(R.string.finished_replies), NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun running(isPicture: Boolean): Notification = Notification.Builder(context, WRITING)
        .setSmallIcon(R.drawable.ic_coco_status)
        .setContentTitle(say(if (isPicture) R.string.coco_is_making_your_picture else R.string.coco_is_writing_your_reply))
        .setProgress(0, 0, true)
        .setOngoing(true)
        .setContentIntent(context.openApp())
        .addAction(Notification.Action.Builder(null, say(R.string.stop), stopIntent()).build())
        .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
        .build()

    fun ended(notice: Pair<String, String>) {
        if (!context.mayNotify()) return
        manager.notify(
            ENDED_ID,
            Notification.Builder(context, READY)
                .setSmallIcon(R.drawable.ic_coco_status)
                .setContentTitle(notice.first)
                .setContentText(notice.second)
                .setContentIntent(context.openApp())
                .setAutoCancel(true)
                .build(),
        )
    }

    /** The reply is on screen now. */
    fun clear() = manager.cancel(ENDED_ID)

    private fun stopIntent() = PendingIntent.getBroadcast(
        context, 0, Intent(context, StopReplyReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val RUNNING_ID = 3
        const val ENDED_ID = 4
        private const val WRITING = "replies_running"
        private const val READY = "replies_finished"
    }
}
