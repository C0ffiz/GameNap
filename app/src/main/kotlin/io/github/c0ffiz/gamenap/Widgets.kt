package io.github.c0ffiz.gamenap

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews
import io.github.c0ffiz.gamenap.core.arr
import io.github.c0ffiz.gamenap.core.bool
import io.github.c0ffiz.gamenap.core.int
import io.github.c0ffiz.gamenap.core.long
import io.github.c0ffiz.gamenap.core.obj
import io.github.c0ffiz.gamenap.core.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.util.Locale

/** VALORANT outside of the app: home screen widgets and one shortcut per account. They only show what the engine has. */
object Widgets {
    const val JOB = 2
    private const val NEXT = "io.github.c0ffiz.gamenap.NEXT_ACCOUNT"
    private val KINDS = listOf(ShopWidget::class.java, RankWidget::class.java, PassWidget::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    private fun ids(context: Context, kind: Class<out GameWidget>) = AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, kind)) ?: IntArray(0)
    fun any(context: Context) = runCatching { KINDS.any { ids(context, it).isNotEmpty() } }.getOrDefault(false)
    private fun choices(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    /** The engine has news: it comes in bursts, drawn once. */
    fun soon(app: MinerApplication) {
        main.post {
            pending?.let(main::removeCallbacks)
            pending = Runnable { pending = null; shortcuts(app); if (app.miner.widgets) draw(app) }.also { main.postDelayed(it, 1_500) }
        }
    }

    /** Android asked (added, every hour, after a restart): show what there is and look for what is new. */
    fun update(context: Context) {
        val app = context.applicationContext as MinerApplication
        app.miner.widgets = any(app)
        draw(app)
        if (!app.miner.widgets) return
        val type = if (app.miner.settings.wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        runCatching { app.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(JOB, ComponentName(app, StoreVisitService::class.java)).setRequiredNetworkType(type).build()) }
    }

    /** The user wants the widget to show the next account. */
    fun received(context: Context, intent: Intent) {
        if (intent.action != NEXT) return
        val app = context.applicationContext as MinerApplication
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        val seats = app.miner.valorantAccounts().map { it.first }
        if (seats.isEmpty()) return
        choices(app).edit().putString("$id", seats[(seats.indexOf(choices(app).getString("$id", seats.first())) + 1) % seats.size]).apply()
        draw(app)
    }

    fun forget(context: Context, gone: IntArray) = choices(context).edit().apply { gone.forEach { remove("$it") } }.apply()

    private fun draw(app: MinerApplication) {
        app.miner.scope.launch {
            val accounts = app.miner.valorantAccounts()
            val glances = HashMap<String, JsonElement>()
            for (kind in KINDS) for (id in ids(app, kind)) runCatching {
                val seat = choices(app).getString("$id", null).takeIf { s -> accounts.any { it.first == s } } ?: accounts.firstOrNull()?.first
                val glance = seat?.let { glances.getOrPut(it) { app.miner.valorantGlance(it) } }
                val views = withContext(Dispatchers.IO) { views(app, kind, glance) }
                views.setTextViewText(R.id.title, accounts.firstOrNull { it.first == seat }?.second ?: app.localized.getString(R.string.widget_empty))
                views.setViewVisibility(R.id.next, if (accounts.size > 1) View.VISIBLE else View.GONE)
                val next = Intent(app, kind).setAction(NEXT).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                views.setOnClickPendingIntent(R.id.next, PendingIntent.getBroadcast(app, id, next, FLAGS))
                views.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(app, id, open(app, seat ?: "valorant"), FLAGS))
                AppWidgetManager.getInstance(app).updateAppWidget(id, views)
            }.onFailure { app.miner.log.warn("app", "widget: ${it.message}") }
        }
    }

    fun open(context: Context, page: String): Intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.PAGE, page)

    internal fun views(app: MinerApplication, kind: Class<out GameWidget>, v: JsonElement?): RemoteViews {
        val text = app.localized
        val number = NumberFormat.getIntegerInstance(Locale.forLanguageTag(app.miner.settings.language))
        fun RemoteViews.countTo(end: Long?) {
            val left = (end ?: 0) - System.currentTimeMillis()
            setViewVisibility(R.id.left, if (left > 0) View.VISIBLE else View.GONE)
            setChronometer(R.id.left, SystemClock.elapsedRealtime() + left, null, left > 0)
        }
        fun RemoteViews.picture(view: Int, url: String?) = picture(app, url)?.let { setImageViewBitmap(view, it) } ?: setImageViewResource(view, android.R.color.transparent)
        return when (kind) {
            ShopWidget::class.java -> RemoteViews(app.packageName, R.layout.widget_shop).apply {
                val shop = v.obj("shop")
                val sales = shop.arr("daily")
                countTo(shop.long("dailyEnds").takeIf { sales.isNotEmpty() })
                for ((i, cell) in CELLS.withIndex()) {
                    val sale = sales.getOrNull(i)
                    setViewVisibility(cell[0], if (sale == null) View.INVISIBLE else View.VISIBLE)
                    if (sale == null) continue
                    picture(cell[1], sale.str("image"))
                    setTextViewText(cell[2], (if (sale.bool("wished") == true) "♥ " else "") + sale.str("name"))
                    setTextViewText(cell[3], "${number.format(sale.int("cost") ?: 0)} VP")
                }
            }
            RankWidget::class.java -> RemoteViews(app.packageName, R.layout.widget_rank).apply {
                val rank = v.obj("rank")
                val last = v.arr("matches").firstOrNull()
                countTo(null)
                picture(R.id.image1, rank.obj("now").str("icon"))
                setTextViewText(R.id.rank, rank.obj("now").str("name")?.ifEmpty { null } ?: text.getString(R.string.widget_unranked))
                setTextViewText(R.id.rr, rank?.let { "${it.int("rr")} RR · ${it.int("wins")}/${it.int("games")}" }.orEmpty())
                val rr = last.int("rr")?.let { if (it > 0) "+$it" else "$it" }
                setTextViewText(R.id.match, last?.let { m -> listOfNotNull(m.str("map"), if (m.bool("teams") == true) "${m.int("us")}–${m.int("them")}" else null, rr, if (m.bool("partial") == true) null else "${m.int("kills")}/${m.int("deaths")}/${m.int("assists")}").joinToString(" · ") }.orEmpty())
                setTextColor(R.id.match, if (last.bool("teams") != true) 0xFFF3F0FA.toInt() else if (last.bool("won") == true) 0xFF5FE0A0.toInt() else 0xFFFF7A86.toInt())
            }
            else -> RemoteViews(app.packageName, R.layout.widget_pass).apply {
                val pass = v.obj("pass")
                val pace = pass.obj("pace")
                val levels = pass.int("levels") ?: 0
                countTo(null)
                setTextViewText(R.id.level, if (levels > 0) text.getString(R.string.widget_level, "${pass.int("level")}", "$levels") else text.getString(R.string.widget_loading))
                setProgressBar(R.id.bar, 1000, if (levels > 0) (pass.int("level") ?: 0) * 1000 / levels else 0, false)
                setTextViewText(R.id.pace, if (pace == null) "" else if (pace.int("left") == 0) text.getString(R.string.widget_done) else text.getString(R.string.widget_pace, number.format(pace.int("perDay") ?: 0)))
                setTextViewText(R.id.wallet, v.obj("wallet")?.let { w -> listOf("vp" to "VP", "rp" to "R", "kc" to "KC").joinToString("   ") { (k, name) -> "${number.format(w.int(k) ?: 0)} $name" } }.orEmpty())
            }
        }
    }

    /** Kept on the phone: a widget is drawn many times, and also without a network. Small, or Android refuses the widget. */
    private fun picture(context: Context, url: String?): Bitmap? {
        if (url.isNullOrEmpty() || !url.startsWith("https://media.valorant-api.com/")) return null
        val file = File(File(context.cacheDir, "widgets").apply { mkdirs() }, Integer.toHexString(url.hashCode()) + ".png")
        if (!file.exists()) runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 8_000; connection.readTimeout = 8_000
            val bytes = connection.inputStream.use { it.readBytes() }
            val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val scale = minOf(1f, 320f / maxOf(full.width, full.height))
            val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
            file.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.onFailure { file.delete() }
        return if (file.exists()) BitmapFactory.decodeFile(file.path) else null
    }

    /** Hold the app's icon: straight to an account. */
    private fun shortcuts(app: MinerApplication) {
        if (Build.VERSION.SDK_INT < 25) return
        val accounts = app.miner.valorantAccounts().take(4)
        runCatching {
            val manager = app.getSystemService(ShortcutManager::class.java)
            if (manager.dynamicShortcuts.map { it.id to it.shortLabel } == accounts.map { it.first to it.second }) return
            manager.dynamicShortcuts = accounts.map { (seat, name) ->
                ShortcutInfo.Builder(app, seat).setShortLabel(name.ifEmpty { "VALORANT" }).setLongLabel("VALORANT · $name").setIcon(Icon.createWithResource(app, R.mipmap.ic_launcher)).setIntent(open(app, seat)).build()
            }
        }
    }

    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private val CELLS = listOf(
        intArrayOf(R.id.cell1, R.id.image1, R.id.name1, R.id.price1), intArrayOf(R.id.cell2, R.id.image2, R.id.name2, R.id.price2),
        intArrayOf(R.id.cell3, R.id.image3, R.id.name3, R.id.price3), intArrayOf(R.id.cell4, R.id.image4, R.id.name4, R.id.price4),
    )
}

/** One kind of widget each: Android knows them by their class. */
abstract class GameWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.update(context)
    override fun onDeleted(context: Context, ids: IntArray) { Widgets.forget(context, ids); Widgets.update(context) }
    override fun onReceive(context: Context, intent: Intent) { super.onReceive(context, intent); Widgets.received(context, intent) }
}
class ShopWidget : GameWidget()
class RankWidget : GameWidget()
class PassWidget : GameWidget()

/** Button in the quick settings: today's shop at a glance, and the way to it. */
class ShopTile : TileService() {
    override fun onStartListening() {
        val app = application as MinerApplication
        app.miner.scope.launch {
            val sales = app.miner.valorantAccounts().flatMap { app.miner.valorantGlance(it.first).obj("shop").arr("daily") }
            val wished = sales.firstOrNull { it.bool("wished") == true }
            withContext(Dispatchers.Main) {
                val tile = qsTile ?: return@withContext
                tile.label = app.localized.getString(R.string.tile_shop)
                tile.state = if (wished != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= 29) tile.subtitle = wished?.str("name")?.let { "♥ $it" } ?: sales.firstOrNull()?.str("name").orEmpty()
                tile.updateTile()
            }
        }
    }

    override fun onClick() {
        val open = Widgets.open(this, "valorant")
        @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) else startActivityAndCollapse(open)
    }
}
