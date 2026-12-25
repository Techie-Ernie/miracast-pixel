package org.miracastbridge.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import org.miracastbridge.App
import org.miracastbridge.CastLog
import org.miracastbridge.R
import org.miracastbridge.discovery.Receiver
import org.miracastbridge.ui.MainActivity

/** Keeps a cast alive while other apps are in front, as Android requires for screen capture. */
class CastService : Service() {
    private val app get() = application as App
    private var session: CastSession? = null
    private var screenLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (session == null) begin(intent)
            ACTION_STOP -> session?.stop() ?: stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val request = pending ?: return stopSelf()
        pending = null
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        // Must come before getMediaProjection.
        startForeground(NOTIFICATION, notification(request.receiver.name), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val consent = intent.getParcelableExtra(EXTRA_CONSENT, Intent::class.java)!!
        val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), consent)
            ?: return stopSelf()
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                val session = session ?: return // The cast is over and this is only the echo of our own stop().
                CastLog.add("Android ended the screen capture")
                session.stop(getString(R.string.capture_ended))
            }
        }, Handler(Looper.getMainLooper()))

        // A dark screen has nothing to show, and the phone may fall asleep in the middle of the stream. Recent
        // versions end the capture themselves, but only if there is a lock screen.
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        // So do not let the screen time out while casting.
        @Suppress("DEPRECATION") // The modern way needs a window, and the user is usually in another app.
        screenLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "miracastbridge:cast").apply { acquire(MAX_CAST_MS) }

        session = CastSession(app, projection, request.receiver, request.options, onState = { app.castState = it }) { message ->
            session = null
            app.castState = CastState.Idle(message)
            stopSelf()
        }.also { it.start() }
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Stay awake long enough to tell the receiver.
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "miracastbridge:goodbye").acquire(GOODBYE_MS)
            session?.stop(getString(R.string.capture_ended))
        }
    }

    private fun notification(receiverName: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CastService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle(getString(R.string.notification_title, receiverName))
            .setContentIntent(open)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_cast), getString(R.string.disconnect), stop).build())
            .build()
    }

    override fun onDestroy() {
        screenLock?.let {
            unregisterReceiver(screenOff)
            if (it.isHeld) it.release()
        }
        session?.stop()
    }

    private class Request(val receiver: Receiver, val options: CastOptions)

    companion object {
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_CONSENT = "consent"
        private const val CHANNEL = "cast"
        private const val NOTIFICATION = 1
        private const val MAX_CAST_MS = 12 * 60 * 60 * 1000L
        private const val GOODBYE_MS = 5_000L

        /** Same process, so this does not have to go through the intent. */
        private var pending: Request? = null

        fun start(context: Context, receiver: Receiver, options: CastOptions, resultCode: Int, consent: Intent) {
            pending = Request(receiver, options)
            context.startForegroundService(
                Intent(context, CastService::class.java).setAction(ACTION_START).putExtra(EXTRA_RESULT, resultCode).putExtra(EXTRA_CONSENT, consent),
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CastService::class.java).setAction(ACTION_STOP))
        }
    }
}
