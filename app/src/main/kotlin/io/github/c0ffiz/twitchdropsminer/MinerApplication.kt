package io.github.c0ffiz.twitchdropsminer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import io.github.c0ffiz.tdm.Event
import io.github.c0ffiz.tdm.Migration
import io.github.c0ffiz.tdm.MinerApp
import io.github.c0ffiz.tdm.Platform
import io.github.c0ffiz.tdm.twitch.TwitchEndpoints
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.Security
import java.util.Locale
import kotlin.concurrent.thread

/** Owns the engine: one [MinerApp] per process, shared by the screen and the foreground service. */
open class MinerApplication : Application() {
    /** Replaced in tests, which must not talk to the real Twitch. */
    protected open val twitchEndpoints = TwitchEndpoints()

    lateinit var miner: MinerApp
        private set
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        // Android's own "BC" is a stub without RSA; JavaSteam asks for "BC" by name to encrypt the Steam password
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
        val secretStore = KeystoreSecrets(this)
        Migration.run(filesDir, secretStore)
        miner = MinerApp(
            dataDir = filesDir,
            platform = object : Platform {
                override val secrets = secretStore
                override val deviceName = "TwitchDropsMiner (${Build.MODEL})"
                override fun describe() = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) ${Build.MANUFACTURER} ${Build.MODEL}, WebView ${
                    if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.versionName else "?"
                }"
                override fun notify(event: Event) = Notifications.event(this@MinerApplication, event)
                override val canReadKlei = true
                override suspend fun kleiPageText() = KleiPage.read(this@MinerApplication)
                override fun forgetKlei() { KleiPage.forget() }
                override fun activityChanged(active: Boolean) {
                    main.post { MinerService.sync(this@MinerApplication, active) }
                }
            },
            version = BuildConfig.VERSION_NAME,
            twitchEndpoints = twitchEndpoints,
        )
        createChannels()
        watchNetwork()
        miner.start()
        // the Python runtime unpacked by the 1.x app (~60 MB); its settings were migrated above
        File(filesDir, "app").takeIf { it.exists() }?.let { old -> thread { old.deleteRecursively() } }
    }

    /** For notifications: the app's own language setting, not the phone's. */
    val localized: Context
        get() = createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(miner.settings.language)) })

    /** Called again when the language changes: Android only updates the names. */
    fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val text = localized
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(Notifications.STATUS, text.getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(Notifications.REWARDS, text.getString(R.string.channel_rewards), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun watchNetwork() {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null

            override fun onAvailable(network: Network) {
                if (current != null && current != network) miner.networkSwitched()
                current = network
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                miner.networkChanged(metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
    }
}
