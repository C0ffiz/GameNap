package io.github.c0ffiz.gamenap

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import io.github.c0ffiz.gamenap.core.Event
import io.github.c0ffiz.gamenap.core.seat

object Notifications {
    const val STATUS = "status"
    const val REWARDS = "rewards"
    const val STATUS_ID = 7001
    private var nextId = 8000

    /** [page]: the tab of the app it opens. */
    fun builder(context: Context, channel: String, page: String? = null): Notification.Builder {
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel) else Notification.Builder(context)
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.PAGE, page)
        return builder.setSmallIcon(R.drawable.ic_stat).setColor(0xFFA67CFF.toInt())
            .setContentIntent(PendingIntent.getActivity(context, page.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    fun event(context: MinerApplication, event: Event) {
        val title = when (event.kind) {
            "drop" -> R.string.got_drop
            "card" -> R.string.got_card
            "gift" -> R.string.got_gift
            "game" -> R.string.got_game
            "finish" -> R.string.finish_claim
            "new_game" -> R.string.new_game
            "signed_out" -> if (event.service == "valorant") R.string.valorant_signed_out else R.string.store_signed_out
            "shop" -> R.string.valorant_shop
            "wish" -> R.string.valorant_wish
            "night" -> R.string.valorant_night
            "penalty" -> R.string.valorant_penalty
            "penalty_over" -> R.string.valorant_penalty_over
            "friend_on" -> R.string.valorant_friend_on
            "friend_message" -> R.string.valorant_friend_message
            "friend_ask" -> R.string.valorant_friend_ask
            "aim_ready" -> R.string.valorant_aim_ready
            "match_found" -> R.string.valorant_match_found
            "match_won" -> R.string.valorant_match_won
            "match_over" -> R.string.valorant_match_over
            else -> R.string.got_achievement
        }
        val text = listOf(event.title, event.detail, event.account).filter { it.isNotEmpty() }.joinToString(" · ")
        val page = if (event.service == "valorant") seat("valorant", event.seat) else if (event.kind in setOf("game", "finish", "new_game", "signed_out")) "stores" else null
        val notification = builder(context, REWARDS, page).setContentTitle(context.localized.getString(title)).setContentText(text).setAutoCancel(true).build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(nextId++, notification) }
    }
}

/**
 * Foreground service in the app's own process: it only keeps that process (and so the engine in
 * [MinerApplication]) alive and awake while something is being farmed.
 */
class MinerService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var shown = ""
    private val miner get() = (application as MinerApplication).miner

    private val refresh = object : Runnable {
        override fun run() {
            val text = miner.summary()
            if (text != shown) {
                shown = text
                getSystemService(NotificationManager::class.java).notify(Notifications.STATUS_ID, notification(text))
            }
            handler.postDelayed(this, 15_000)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification(miner.summary())
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(Notifications.STATUS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(Notifications.STATUS_ID, notification)
        } catch (e: IllegalStateException) { // Android 12+: restarted while in the background without a battery exemption
            Log.w("GameNap", "Foreground not allowed now", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!miner.isActive()) { // restarted by Android after everything was switched off
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gamenap:farming").apply { acquire() }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "gamenap:farming").apply { acquire() }
        }
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, 2_000)
        return START_STICKY // the engine resumes by itself when the process comes back
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        wake?.release()
        wifi?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification {
        val builder = Notifications.builder(this, Notifications.STATUS)
            .setContentTitle((application as MinerApplication).localized.getString(R.string.farming)).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text.replace(" · ", "\n")))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    companion object {
        fun sync(context: Context, active: Boolean) {
            val intent = Intent(context, MinerService::class.java)
            if (!active) { context.stopService(intent); return }
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w("GameNap", "Foreground service not allowed now", e) // started from the background: MainActivity tries again
            }
        }
    }
}

/** Starts the process after a reboot (if asked to) or an app update; the engine then resumes what was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val miner = (context.applicationContext as MinerApplication).miner
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && !miner.settings.startOnBoot) return miner.pauseUntilOpened()
        if (miner.isActive()) MinerService.sync(context, true)
    }
}
