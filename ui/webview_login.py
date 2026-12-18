"""
In-app Twitch login on Android: an android.webkit.WebView showing Twitch's own
login page (core/browser_login.py), polled until the post-login redirect URL
carries the access token.

The WebView is added on top of the Kivy surface, leaving `bottom_margin` pixels
free at the bottom so the Kivy "Cancel" button on the LoginScreen stays visible.
All WebView calls run on the Android UI thread (run_on_ui_thread); the Kivy
side only polls the last URL it saw.
"""
from __future__ import annotations

import logging

from kivy.clock import Clock

from core.browser_login import extract_token

logger = logging.getLogger("TwitchDrops.UI")

# A regular mobile Chrome user agent: Twitch's login page may refuse embedded
# WebViews identified by the default "; wv" user agent.
MOBILE_CHROME_UA = (
    "Mozilla/5.0 (Linux; Android 14; SM-S711B) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/156.0.0.0 Mobile Safari/537.36"
)

try:
    from jnius import autoclass, cast  # type: ignore[import]
    from android.runnable import run_on_ui_thread  # type: ignore[import]
    autoclass("org.kivy.android.PythonActivity")
    IS_ANDROID = True
except Exception:  # desktop / headless: no WebView
    IS_ANDROID = False

    def run_on_ui_thread(func):  # type: ignore[no-redef]
        return func


class AndroidWebLogin:
    """Shows the Twitch login page and calls on_token(token) once logged in."""

    def __init__(self, url: str, on_token, *, bottom_margin: int = 0):
        self._url = url
        self._on_token = on_token
        self._bottom_margin = int(bottom_margin)
        self._webview = None
        self._last_url = ""
        self._poll_event = None

    def open(self) -> None:
        self._create()
        self._poll_event = Clock.schedule_interval(self._poll, 0.5)

    def close(self) -> None:
        if self._poll_event is not None:
            self._poll_event.cancel()
            self._poll_event = None
        self._destroy()

    @run_on_ui_thread
    def _create(self) -> None:
        try:
            WebView = autoclass("android.webkit.WebView")
            WebViewClient = autoclass("android.webkit.WebViewClient")
            FrameLayoutParams = autoclass("android.widget.FrameLayout$LayoutParams")
            Gravity = autoclass("android.view.Gravity")
            CookieManager = autoclass("android.webkit.CookieManager")
            activity = autoclass("org.kivy.android.PythonActivity").mActivity

            webview = WebView(activity)
            settings = webview.getSettings()
            settings.setJavaScriptEnabled(True)
            settings.setDomStorageEnabled(True)
            settings.setUserAgentString(MOBILE_CHROME_UA)
            CookieManager.getInstance().setAcceptCookie(True)
            # keep navigation inside the WebView instead of opening the external browser
            webview.setWebViewClient(WebViewClient())
            R_id = autoclass("android.R$id")
            content = activity.findViewById(R_id.content)  # area below the status bar
            height = (content.getHeight() if content is not None else 0) - self._bottom_margin
            params = FrameLayoutParams(-1, height if height > 0 else -1, Gravity.TOP)
            activity.addContentView(webview, params)
            webview.loadUrl(self._url)
            self._webview = webview
            logger.info("[Login] WebView opened")
        except Exception as exc:
            logger.error("[Login] could not open the WebView: %s", exc)

    @run_on_ui_thread
    def _read_url(self) -> None:
        if self._webview is not None:
            try:
                self._last_url = self._webview.getUrl() or ""
            except Exception:
                pass

    def _poll(self, dt):
        self._read_url()  # async on the UI thread; _last_url is read on the next tick
        token = extract_token(self._last_url)
        if token:
            logger.info("[Login] access token received")
            self.close()
            self._on_token(token)
            return False
        return True

    @run_on_ui_thread
    def _destroy(self) -> None:
        webview, self._webview = self._webview, None
        if webview is None:
            return
        try:
            parent = webview.getParent()
            if parent is not None:
                cast("android.view.ViewGroup", parent).removeView(webview)
            webview.destroy()
        except Exception as exc:
            logger.warning("[Login] WebView cleanup failed: %s", exc)


@run_on_ui_thread
def clear_web_session() -> None:
    """Forget the Twitch website session (cookies) — used on logout to allow switching accounts."""
    if not IS_ANDROID:
        return
    try:
        CookieManager = autoclass("android.webkit.CookieManager")
        manager = CookieManager.getInstance()
        manager.removeAllCookies(None)
        manager.flush()
    except Exception as exc:
        logger.warning("[Login] could not clear WebView cookies: %s", exc)
