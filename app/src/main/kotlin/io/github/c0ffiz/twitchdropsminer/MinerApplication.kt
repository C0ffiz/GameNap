package io.github.c0ffiz.twitchdropsminer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.c0ffiz.tdm.Event
import io.github.c0ffiz.tdm.Migration
import io.github.c0ffiz.tdm.MinerApp
import io.github.c0ffiz.tdm.Platform

/** Owns the engine: one [MinerApp] per process, shared by the screen and the foreground service. */
class MinerApplication : Application() {
    lateinit var miner: MinerApp
        private set
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        createChannels()
        val secretStore = KeystoreSecrets(this)
        Migration.run(filesDir, secretStore)
        miner = MinerApp(
            dataDir = filesDir,
            platform = object : Platform {
                override val secrets = secretStore
                override val deviceName = "TwitchDropsMiner (${Build.MODEL})"
                override fun notify(event: Event) = Notifications.event(this@MinerApplication, event)
                override fun activityChanged(active: Boolean) {
                    main.post { MinerService.sync(this@MinerApplication, active) }
                }
            },
            version = BuildConfig.VERSION_NAME,
        )
        watchNetwork()
        miner.start()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(Notifications.STATUS, getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(Notifications.REWARDS, getString(R.string.channel_rewards), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun watchNetwork() {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                miner.networkChanged(metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
    }
}
