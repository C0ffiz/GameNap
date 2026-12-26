package io.github.c0ffiz.gamenap

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Presentation
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.c0ffiz.gamenap.core.SameAccount
import io.github.c0ffiz.gamenap.core.json
import io.github.c0ffiz.gamenap.core.seatBase
import io.github.c0ffiz.gamenap.core.stores.ClaimEnd
import io.github.c0ffiz.gamenap.core.stores.NeedsConsent
import io.github.c0ffiz.gamenap.core.stores.Page
import io.github.c0ffiz.gamenap.core.stores.Pages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import kotlin.coroutines.resume

/** The shops' web pages: a WebView the user sees ([StoreActivity]) or not ([StorePages.hidden]). */
private class WebPage(private val web: WebView) : Page {
    override suspend fun open(url: String) = withContext(Dispatchers.Main) { web.loadUrl(url) }

    override suspend fun run(script: String): String = withContext(Dispatchers.Main) {
        // the answer never comes if the page is replaced meanwhile
        withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { cont ->
                web.evaluateJavascript(script) { answer ->
                    if (cont.isActive) cont.resume(runCatching { json.parseToJsonElement(answer).jsonPrimitive }.getOrNull()?.takeIf { it.isString }?.content.orEmpty())
                }
            }
        }.orEmpty()
    }
}

private open class StoreClient : WebViewClient() {
    /** Only web pages: a shop's "open our launcher" links lead nowhere on a phone. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"

    /** Without this a crash of the page's process would take the whole app (and the farming) down. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = true
}

@SuppressLint("SetJavaScriptEnabled")
private fun storeWebView(context: Context, seat: String) = WebView(context).apply {
    Profiles.use(this, seat)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.useWideViewPort = true
    Profiles.cookies(seat).setAcceptCookie(true)
    Profiles.cookies(seat).setAcceptThirdPartyCookies(this, true) // the shops' captchas live on other sites
    webViewClient = StoreClient()
}

class StorePages(private val context: Context, private val seat: String = "") : Pages {
    override fun of(seat: String) = StorePages(context, seat)
    override val separate get() = Profiles.separate

    /**
     * Shops draw their checkout with animations, which stop in a WebView that is on no screen: give it
     * one of its own, a private virtual display whose picture goes nowhere.
     */
    override suspend fun hidden(use: suspend (Page) -> Unit) = withContext(Dispatchers.Main) {
        val images = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2)
        images.setOnImageAvailableListener({ runCatching { it.acquireLatestImage()?.close() } }, Handler(Looper.getMainLooper()))
        val display = runCatching {
            context.getSystemService(DisplayManager::class.java).createVirtualDisplay("claim", WIDTH, HEIGHT, DPI, images.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
        }.getOrNull()
        var web: WebView? = null
        val window = runCatching {
            Presentation(context, display!!.display).also { web = storeWebView(it.context, seat); it.setContentView(web!!); it.show() }
        }.getOrNull()
        if (window == null) { // no such display on this device: a page that is only laid out works for most shops too
            web?.destroy()
            web = storeWebView(context, seat).apply {
                measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY))
                layout(0, 0, WIDTH, HEIGHT)
            }
        }
        try {
            use(WebPage(web!!))
            Profiles.cookies(seat).flush()
        } finally {
            runCatching { window?.dismiss() }
            web?.destroy()
            display?.release()
            images.close()
        }
    }

    override fun forget(sites: List<String>) { Handler(Looper.getMainLooper()).post { Profiles.forget(seat, sites) } }

    override fun cookies(site: String): String? = Profiles.cookies(seat).getCookie(site)

    override fun keepCookies(site: String, headers: List<String>) {
        val cookies = Profiles.cookies(seat)
        for (cookie in headers) cookies.setCookie(site, cookie)
        cookies.flush()
    }

    override fun wakeAt(time: Long?) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (time == null) return jobs.cancel(JOB)
        val wifiOnly = (context as MinerApplication).miner.settings.wifiOnly
        val job = JobInfo.Builder(JOB, ComponentName(context, StoreVisitService::class.java))
            .setMinimumLatency((time - System.currentTimeMillis()).coerceAtLeast(60_000))
            .setRequiredNetworkType(if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
        runCatching { jobs.schedule(job.build()) }
    }

    private companion object {
        const val JOB = 1
        const val WIDTH = 720
        const val HEIGHT = 1440
        const val DPI = 280 // a 411 dp wide phone
    }
}

/** Android starts the app here when a visit is due: no service runs in between. */
class StoreVisitService : JobService() {
    private var visit: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val miner = (application as MinerApplication).miner
        visit = miner.scope.launch {
            runCatching { if (params.jobId == Widgets.JOB) miner.valorantFreshen() else miner.visits() } // a visit also schedules the next one
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { visit?.cancel(); return true }
}

/** A shop's page on screen: to sign in, or to finish a claim that needs the user. */
class StoreActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var pages: FrameLayout
    private lateinit var hint: TextView
    private var popup: WebView? = null

    /** Where the page was when first touched: "back" doesn't go through the redirects that led there. */
    private var landed = -1

    /** `epic`, `epic@2`, `valorant`… */
    private lateinit var shop: String

    /** Every address the page goes through: Riot's carries the answer only for a moment. */
    private val visited = Channel<String>(Channel.UNLIMITED)
    private val app get() = application as MinerApplication
    private var work: Job? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shop = intent.getStringExtra(SHOP)!!
        val offer = intent.getStringExtra(OFFER)
        web = storeWebView(this, shop).also(::allowWindows).apply {
            // the sign-in went on: its second window did its part, and GOG doesn't close it
            webViewClient = object : StoreClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    visited.trySend(url)
                    closePopup()
                    if (offer == null) cover(app.miner.isAnswer(shop, url))
                }
                override fun onPageFinished(view: WebView, url: String) { loaded.value++ }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame) visited.trySend(request.url.toString())
                    return super.shouldOverrideUrlLoading(view, request)
                }
            }
        }
        finishing = TextView(this).apply {
            text = app.localized.getString(R.string.finishing_sign_in); textSize = 16f; gravity = Gravity.CENTER
            setTextColor(0xFFF3F0FA.toInt()); setBackgroundColor(0xFF0B0912.toInt()); visibility = View.GONE; isClickable = true
        }
        web.setOnTouchListener { _, _ -> if (landed < 0) landed = web.copyBackForwardList().currentIndex; false }
        pages = FrameLayout(this).apply { addView(web); addView(finishing) }
        val density = resources.displayMetrics.density
        hint = TextView(this).apply {
            setTextColor(0xFFF3F0FA.toInt()); setBackgroundColor(0xFF1F1A2D.toInt())
            textSize = 14f; gravity = Gravity.CENTER
            val pad = (12 * density).toInt(); setPadding(pad, pad, pad, pad)
            visibility = if (offer == null) View.GONE else View.VISIBLE
        }
        say(R.string.claim_working)
        if (seatBase(shop) == "valorant") { say(R.string.riot_stay_signed_in); hint.visibility = View.VISIBLE }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0912.toInt())
            addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(hint, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { view, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
        work = app.miner.scope.launch(Dispatchers.Main) { if (offer == null) signIn(shop) else claim(shop, offer) }
    }

    /**
     * "Sign in with Google" and the like may open a second window that reports to the page which opened it
     * (GOG does). In a single WebView it would replace that page, and the sign-in ends on a blank screen.
     */
    private fun allowWindows(page: WebView) {
        page.settings.setSupportMultipleWindows(true)
        page.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                closePopup()
                val window = storeWebView(this@StoreActivity, shop).also(::allowWindows)
                popup = window
                pages.addView(window)
                (resultMsg.obj as WebView.WebViewTransport).webView = window
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) { if (window === popup) closePopup() }
        }
    }

    private fun closePopup() {
        val window = popup ?: return
        popup = null
        pages.removeView(window)
        window.post { window.destroy() } // not while it is still calling us
    }

    private var done = false
    private var asked = ""

    /** The shop's condition, for the user to read, accept or refuse; nothing is accepted on its own. */
    internal suspend fun askConsent(step: NeedsConsent): Boolean = suspendCancellableCoroutine { answer ->
        val text = app.localized
        val dialog = AlertDialog.Builder(this).setTitle(text.getString(if (step.privacy) R.string.accept_privacy else R.string.accept_eula)).setMessage(text.getString(R.string.accept_message))
            .setPositiveButton(text.getString(R.string.accept)) { _, _ -> if (answer.isActive) answer.resume(true) }
            .setNegativeButton(text.getString(R.string.cancel)) { _, _ -> if (answer.isActive) answer.resume(false) }
            .setNeutralButton(text.getString(R.string.read), null)
            .setOnCancelListener { if (answer.isActive) answer.resume(false) }.create()
        dialog.show()
        // reading doesn't close the question
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(step.document))) } }
        answer.invokeOnCancellation { runCatching { dialog.dismiss() } }
    }

    /** An address for the log: no query, it may hold codes. */
    private fun place(url: String) = url.substringAfter("//").substringBefore('?').substringBefore('#').take(80)

    private fun say(text: Int) { hint.text = app.localized.getString(text) }

    private lateinit var finishing: TextView
    private fun cover(on: Boolean) { finishing.visibility = if (on) View.VISIBLE else View.GONE }

    /** Pages loaded so far: tells the page we asked for from the one it replaces. */
    private val loaded = MutableStateFlow(0)
    private suspend fun load(page: Page, url: String) {
        val before = loaded.value
        while (visited.tryReceive().isSuccess) Unit
        page.open(url)
        // until then the old page is still there, and would be taken for the new answer
        withTimeoutOrNull(20_000) { loaded.first { it > before } }
    }

    private suspend fun signIn(shop: String) {
        val page = WebPage(web)
        page.open(app.miner.signInPage(shop))
        var away = 0
        var helped = 0
        var silent = 0
        while (true) {
            val passed = withTimeoutOrNull(700) { visited.receive() }
            val url = passed ?: web.url.orEmpty()
            val text = if (passed != null) "" else page.run("document.body && document.body.innerText.length < 4000 ? document.body.innerText : ''")
            try {
                if (!app.miner.signIn(shop, url, text)) {
                    val next = app.miner.strayed(shop, url)
                    // an answer that never comes: back to the page the user can use
                    silent = if (passed == null && app.miner.isAnswer(shop, url)) silent + 1 else 0
                    if (silent >= 15) { silent = 0; app.miner.log.warn(shop, "sign-in: no answer"); load(page, app.miner.signInPage(shop)); continue }
                    away = if (next != null && passed == null) away + 1 else if (next == null) 0 else away
                    if (away >= 4 && helped++ < 3) { away = 0; app.miner.log.info(shop, "sign-in: ended on ${place(url)}, going on"); page.open(next!!) }
                    continue
                }
                done = true
                Profiles.cookies(shop).flush()
                return finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SameAccount) {
                Toast.makeText(this, app.localized.getString(R.string.same_account), Toast.LENGTH_LONG).show()
                return finish()
            } catch (e: NeedsConsent) {
                // asked once per ticket: if the shop asks again for the same, its own page must solve it
                if (e.ticket == asked) {
                    app.miner.log.warn(shop, "sign-in: ${e.message} again")
                    asked = ""
                    say(R.string.finish_on_page); hint.visibility = View.VISIBLE
                    load(page, ACCOUNT)
                    delay(60_000)
                } else {
                    asked = e.ticket
                    if (!askConsent(e)) return finish()
                    try { app.miner.agree(shop, e) } catch (x: IOException) { app.miner.log.warn(shop, "sign-in: ${e.message}: ${x.message}") }
                }
                load(page, app.miner.resumePage(shop)) // already signed in there: no sign-in page again
            } catch (e: Exception) { // the page explains itself; the code goes to the log for a report
                app.miner.log.warn(shop, "sign-in: ${e.message}")
                hint.text = app.localized.getString(R.string.sign_in_problem, e.message)
                hint.visibility = View.VISIBLE
                cover(false)
                delay(5_000)
                // codes work once: get a new one. Other problems (new terms to accept) are explained on this page
                if (e is IOException) load(page, app.miner.signInPage(shop))
            }
        }
    }

    private suspend fun claim(shop: String, offer: String) {
        val end = try {
            app.miner.claimOnScreen(WebPage(web), shop, offer) { step ->
                runOnUiThread { say(if (step.startsWith("user:") || step == "signed_out") R.string.claim_your_turn else R.string.claim_working) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.miner.log.warn(shop, "claim: ${e.message}")
            ClaimEnd.FAILED
        }
        Profiles.cookies(shop).flush()
        say(when (end) {
            ClaimEnd.CLAIMED -> R.string.claim_done
            ClaimEnd.OWNED -> R.string.claim_owned
            ClaimEnd.UNAVAILABLE -> R.string.claim_unavailable
            ClaimEnd.NOT_FREE -> R.string.claim_not_free
            else -> R.string.claim_your_turn
        })
        if (end == ClaimEnd.CLAIMED || end == ClaimEnd.OWNED) { delay(1_800); finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        popup?.let { return if (it.canGoBack()) it.goBack() else closePopup() }
        @Suppress("DEPRECATION")
        if (intent.getStringExtra(OFFER) == null && landed >= 0 && web.canGoBack() && web.copyBackForwardList().currentIndex > landed) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (intent.getStringExtra(OFFER) == null && !done) app.miner.log.info(shop, "sign-in: closed on ${place(web.url.orEmpty())}")
        work?.cancel()
        closePopup()
        web.destroy()
        super.onDestroy()
    }

    companion object {
        /** Epic shows what an account still owes after a sign-in here. */
        private const val ACCOUNT = "https://www.epicgames.com/id/login?redirectUrl=https%3A%2F%2Fwww.epicgames.com%2Faccount%2Fpersonal"
        const val SHOP = "shop"
        const val OFFER = "offer"
    }
}
