package com.autocodelt.service

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import com.autocodelt.R
import com.autocodelt.data.Repository
import com.autocodelt.data.Settings
import com.autocodelt.engine.AutomationEngine
import com.autocodelt.engine.EngineBus
import com.autocodelt.engine.RunState
import com.autocodelt.engine.UiDriver
import com.autocodelt.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * The automation lives here: an accessibility service is kept alive by the system, which makes
 * it the most stable place to run a long job in the background.
 */
class LtAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: LtAccessibilityService? = null
        private const val CHANNEL = "run"
        private const val NOTIF_ID = 77
        private const val ACTION_PAUSE = "com.autocodelt.PAUSE"
        private const val ACTION_RESUME = "com.autocodelt.RESUME"
        private const val ACTION_STOP = "com.autocodelt.STOP"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var ui: UiDriver
        private set
    lateinit var engine: AutomationEngine
        private set

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_PAUSE -> engine.pause()
                ACTION_RESUME -> engine.resume()
                ACTION_STOP -> engine.stop()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ui = UiDriver(this)
        engine = AutomationEngine(this, Repository(this), Settings(this))

        val filter = IntentFilter().apply {
            addAction(ACTION_PAUSE); addAction(ACTION_RESUME); addAction(ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(controlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(controlReceiver, filter)

        createChannel()
        scope.launch {
            EngineBus.status.collectLatest { s ->
                if (s.state == RunState.RUNNING || s.state == RunState.PAUSED) holdScreen() else releaseScreen()
                if (s.state == RunState.IDLE) cancelNotification() else postNotification(s.state, s.message, s.currentCode)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* polled by the engine */ }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        runCatching { unregisterReceiver(controlReceiver) }
        scope.cancel()
        releaseScreen()
        cancelNotification()
        return super.onUnbind(intent)
    }

    // ------------------------------------------------------------------ commands from the UI

    fun startBatch(batchId: Long) = engine.start(scope, batchId)
    fun pauseRun() = engine.pause()
    fun resumeRun() = engine.resume()
    fun stopRun() = engine.stop()

    /** Shows the Auto Code LT screen (report) after a stop. */
    fun bringAppToFront() {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { startActivity(i) }
    }

    // ------------------------------------------------------------------ notification

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "حالة التنفيذ", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun action(title: String, act: String, code: Int): NotificationCompat.Action {
        val pi = PendingIntent.getBroadcast(
            this, code, Intent(act).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action(0, title, pi)
    }

    private var wakeLock: PowerManager.WakeLock? = null

    /** Keeps the screen on while a batch runs (gestures and screenshots need an awake screen). */
    @Suppress("DEPRECATION")
    private fun holdScreen() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "AutoCodeLT:run").also {
                it.acquire(6 * 60 * 60 * 1000L)
            }
        }
    }

    private fun releaseScreen() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun postNotification(state: RunState, msg: String, code: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Auto Code LT")
            .setContentText(if (code.isNotEmpty()) "$msg — $code" else msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(state == RunState.RUNNING || state == RunState.PAUSED)
        if (state == RunState.RUNNING) {
            b.addAction(action("إيقاف مؤقت", ACTION_PAUSE, 1))
            b.addAction(action("إيقاف نهائي", ACTION_STOP, 3))
        } else if (state == RunState.PAUSED) {
            b.addAction(action("استكمال", ACTION_RESUME, 2))
            b.addAction(action("إيقاف نهائي", ACTION_STOP, 3))
        }
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, b.build())
        }
    }

    private fun cancelNotification() {
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
    }
}
