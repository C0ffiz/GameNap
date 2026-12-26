package io.github.c0ffiz.gamenap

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
import io.github.c0ffiz.gamenap.core.Event
import io.github.c0ffiz.gamenap.core.MinerApp
import io.github.c0ffiz.gamenap.core.Platform
import io.github.c0ffiz.gamenap.core.Updates
import io.github.c0ffiz.gamenap.core.stores.EpicEndpoints
import io.github.c0ffiz.gamenap.core.stores.GogEndpoints
import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import io.github.c0ffiz.gamenap.core.valorant.RiotEndpoints
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.Security
import java.util.Locale

/** Owns the engine: one [MinerApp] per process, shared by the screen and the foreground service. */
open class MinerApplication : Application() {
    /** Replaced in tests, which must not talk to the real Twitch. */
    protected open val twitchEndpoints = TwitchEndpoints()
    protected open val epicEndpoints = EpicEndpoints()
    protected open val gogEndpoints = GogEndpoints()
    protected open val riotEndpoints = RiotEndpoints()
    protected open val updatesUrl = Updates.LATEST

    lateinit var miner: MinerApp
        private set
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        // Android's own "BC" is a stub without RSA; JavaSteam asks for "BC" by name to encrypt the Steam password
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
        val secretStore = KeystoreSecrets(this)
        miner = MinerApp(
            dataDir = filesDir,
            platform = object : Platform {
                override val secrets = secretStore
                override val deviceName = "GameNap (${Build.MODEL})"
                override fun describe() = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) ${Build.MANUFACTURER} ${Build.MODEL}, WebView ${
                    if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.versionName else "?"
                }"
                override fun notify(event: Event) = Notifications.event(this@MinerApplication, event)
                override val canReadKlei = true
                override suspend fun kleiPageText(seat: String) = KleiPage.read(this@MinerApplication, seat)
                override fun forgetKlei(seat: String) { KleiPage.forget(seat) }
                // the debug app is another package: a release can't replace it
                override val installUpdate: ((File) -> Unit)? = if (BuildConfig.DEBUG) null else { apk -> AppUpdate.install(this@MinerApplication, apk) }
                override val pages = StorePages(this@MinerApplication)
                override fun valorantChanged(seat: String) = Widgets.soon(this@MinerApplication)
                override fun activityChanged(active: Boolean) {
                    main.post { MinerService.sync(this@MinerApplication, active) }
                }
            },
            version = BuildConfig.VERSION_NAME,
            twitchEndpoints = twitchEndpoints,
            epicEndpoints = epicEndpoints,
            gogEndpoints = gogEndpoints,
            riotEndpoints = riotEndpoints,
            updatesUrl = updatesUrl,
        )
        createChannels()
        watchNetwork()
        miner.widgets = Widgets.any(this)
        miner.start()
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
