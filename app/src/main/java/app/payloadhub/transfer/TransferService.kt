package app.payloadhub.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.text.format.Formatter
import app.payloadhub.Graph
import app.payloadhub.MainActivity
import app.payloadhub.R
import app.payloadhub.ui.reason
import app.payloadhub.ui.span
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the queue moving with the screen off or another app open. */
class TransferService : Service() {
    private var job: Job? = null
    /** Everything that ended since the service started. */
    private val ended = mutableListOf<Transfer>()
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock

    override fun attachBaseContext(base: Context) = super.attachBaseContext(base.createConfigurationContext(Graph.prefs.override(base.resources.configuration)))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val m = getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.queue), NotificationManager.IMPORTANCE_LOW))
        m.createNotificationChannel(NotificationChannel(ENDED, getString(R.string.finished_channel), NotificationManager.IMPORTANCE_DEFAULT))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "payloadhub:transfer").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "payloadhub:transfer").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        try {
            startForeground(PROGRESS, progress(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: IllegalStateException) {
            stopSelf() // Android refused because the app is in the background; the queue goes on while it can
            return START_NOT_STICKY
        }
        wake.acquire(6 * 60 * 60 * 1000L)
        wifi.acquire()
        clearResult(this)
        if (job == null) job = Graph.scope.launch { follow() }
        when (intent?.action) {
            PAUSE -> Graph.transfers.pauseAll()
            RESUME -> Graph.transfers.resumeAll()
            else -> Graph.transfers.wake() // also when Android brings the service back after closing the app
        }
        return START_STICKY
    }

    private suspend fun follow() = coroutineScope {
        val m = getSystemService(NotificationManager::class.java)
        val listen = launch(start = CoroutineStart.UNDISPATCHED) { Graph.transfers.ended.collect { t -> ended.removeAll { it.id == t.id }; ended += t } }
        var idle = 0
        while (idle < 2) {
            delay(1_000)
            if (Graph.transfers.items.value.any { it.active }) { idle = 0; m.notify(PROGRESS, progress()) } else idle++
        }
        listen.cancel()
        result()?.let { m.notify(RESULT, it) }
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) { Graph.transfers.pauseAll(); result()?.let { getSystemService(NotificationManager::class.java).notify(RESULT, it) }; stopSelf() }

    override fun onDestroy() {
        job?.cancel()
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
        running = false
        super.onDestroy()
        // something may have entered the queue while the service was closing
        if (Graph.transfers.items.value.any { it.active }) start(applicationContext)
    }

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.OPEN_QUEUE), PendingIntent.FLAG_IMMUTABLE)

    private fun action(name: String, label: Int) = Notification.Action.Builder(null, getString(label),
        PendingIntent.getForegroundService(this, 0, Intent(this, TransferService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)).build()

    private fun size(n: Long) = Formatter.formatShortFileSize(this, n)

    private fun progress(): Notification {
        val active = Graph.transfers.items.value.filter { it.active }
        // what already finished stays in the count, so the bar never walks back
        val before = ended.filter { it.state == State.DONE }.sumOf { it.size }
        val total = active.sumOf { it.size } + before
        val done = active.sumOf { it.done } + before
        val speed = Graph.transfers.speeds.value.values.sum()
        val running = active.firstOrNull { it.state == State.RUNNING }
        val installing = running?.takeIf { active.none { it.state == State.RUNNING && !it.installing } }
        val text = if (installing != null) (installing.percent?.let { getString(R.string.installing_n, it) } ?: getString(R.string.installing)) else listOfNotNull("${size(done)} / ${size(total)}", if (speed > 0) size(speed) + "/s" else null, if (speed > 0) getString(R.string.time_left, span((total - done) / speed)) else null).joinToString("  ·  ")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(running?.name ?: getString(R.string.queue))
            .setContentText(text)
            .setSubText(if (active.size > 1) resources.getQuantityString(R.plurals.files_left, active.size, active.size) else null)
            .setProgress(1000, if (installing != null) (installing.percent ?: 0) * 10 else if (total > 0) (done * 1000 / total).toInt() else 0, if (installing != null) installing.percent == null else total == 0L)
            .setCategory(Notification.CATEGORY_PROGRESS).setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(PAUSE, R.string.pause))
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).build()
    }

    /** What is left to say when the queue stops. Nothing when the app is on screen, which already shows it. */
    private fun result(): Notification? {
        val paused = Graph.transfers.items.value.count { it.state == State.PAUSED }
        val failed = ended.filter { it.state == State.FAILED }
        val done = ended.filter { it.state == State.DONE }
        if (Graph.link.visible.value) return null
        if (paused == 0 && (!Graph.prefs.now.notifyDone || ended.isEmpty())) return null
        val b = Notification.Builder(this, if (paused > 0) CHANNEL else ENDED).setSmallIcon(R.drawable.ic_notification).setAutoCancel(true).setContentIntent(open())
        when {
            paused > 0 -> b.setContentTitle(getString(R.string.transfers_paused)).setContentText(resources.getQuantityString(R.plurals.files_left, paused, paused)).addAction(action(RESUME, R.string.resume))
            failed.isNotEmpty() -> b.setContentTitle(if (failed.size == 1) failed[0].name else getString(R.string.n_failed, failed.size)).setContentText(reason(this, failed[0].error)).addAction(action(RESUME, R.string.retry))
            else -> b.setContentTitle(if (done.size == 1) done[0].name else getString(R.string.n_done, done.size)).setContentText(getString(if (done.all { it.install && it.confirmed }) R.string.pkg_done else if (done.all { it.install }) R.string.pkg_requested else R.string.done) + "  ·  " + size(done.sumOf { it.size }))
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "transfers"
        private const val ENDED = "ended"
        private const val PROGRESS = 1
        private const val RESULT = 2
        private const val PAUSE = "app.payloadhub.PAUSE"
        private const val RESUME = "app.payloadhub.RESUME"
        private var running = false
        /** The last result is old news once the app is open or something new is moving. */
        fun clearResult(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(RESULT)
        fun start(ctx: Context) {
            if (running) return
            running = runCatching { ctx.startForegroundService(Intent(ctx, TransferService::class.java)) }.isSuccess
        }
    }
}
