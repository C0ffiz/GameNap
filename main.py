"""TwitchDropsMiner Android - Main Application"""
import asyncio
import logging
import os
import sys
import traceback
import threading
from kivy.clock import Clock
from kivy.core.window import Window
from kivy.uix.screenmanager import ScreenManager
from kivymd.app import MDApp
from kivymd.uix.snackbar import MDSnackbar, MDSnackbarText  # Android-specific: KivyMD 2.x API
from core.settings import Settings
from core.twitch_client import TwitchClient
from core.foreground_service import ForegroundServiceManager
from ui.screens import LoginScreen, AppScreen, ChannelsScreen, LogsScreen

logging.basicConfig(level=logging.DEBUG, format='%(asctime)s [%(name)s] %(levelname)s - %(message)s')

# p4a's OpenSSL doesn't use the Android CA store: point Python's default SSL context
# (urllib, used by Kivy's AsyncImage for the game box art) at certifi's bundle.
try:
    import certifi
    os.environ.setdefault("SSL_CERT_FILE", certifi.where())
except Exception:
    pass
logger = logging.getLogger("TwitchDrops")


class TwitchDropsMinerApp(MDApp):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.title = "TwitchDropsMiner"
        self.theme_cls.primary_palette = "Purple"
        self.theme_cls.theme_style = "Dark"
        self.settings = None  # Android-specific: deferred — Settings() needs App running for get_app_paths()
        self.twitch_client = None
        self.screen_manager = None
        self.logs = []
        self.fg_service = ForegroundServiceManager()
        self.loop = asyncio.new_event_loop()
        self._ui_lock = threading.Lock()
        self._ui_pending = {}  # func -> latest args, see _update_ui_latest()
        self.async_thread = threading.Thread(target=self._run_event_loop, daemon=True)
        self.async_thread.start()
        self._setup_exception_handlers()
        logger.debug("TwitchDropsMinerApp initialized")

    def _run_event_loop(self):
        asyncio.set_event_loop(self.loop)
        self.loop.run_forever()

    def _setup_exception_handlers(self):
        """Install global exception hooks so crashes reach adb logcat verbatim."""
        def _excepthook(exc_type, exc_value, exc_tb):
            logger.critical(
                "Uncaught exception:\n%s",
                "".join(traceback.format_exception(exc_type, exc_value, exc_tb))
            )
            sys.__excepthook__(exc_type, exc_value, exc_tb)

        sys.excepthook = _excepthook

        def _asyncio_excepthook(loop, context):
            exc = context.get("exception")
            if exc:
                logger.critical(
                    "Unhandled asyncio exception: %s\n%s",
                    context.get("message", ""),
                    "".join(traceback.format_exception(type(exc), exc, exc.__traceback__))
                )
            else:
                logger.error("asyncio error: %s", context.get("message", "Unknown"))

        self.loop.set_exception_handler(_asyncio_excepthook)

        # Mirror engine warnings/errors (with tracebacks) on the Logs screen, so problems
        # like connection retries are visible without adb logcat.
        app = self

        class _LogsScreenHandler(logging.Handler):
            def emit(self, record):
                try:
                    app._append_log(self.format(record))
                except Exception:
                    pass

        handler = _LogsScreenHandler(level=logging.WARNING)
        handler.setFormatter(logging.Formatter('%(asctime)s %(levelname)s: %(message)s', '%H:%M:%S'))
        logging.getLogger("TwitchDrops").addHandler(handler)

    def build(self):
        logger.debug("build() start")
        self.settings = Settings()  # Android-specific: deferred — App must be running for get_app_paths()
        logger.debug("Settings loaded: user_data_dir=%s", getattr(self, 'user_data_dir', 'N/A'))
        self.screen_manager = ScreenManager()
        # Phase 1 navigation architecture: LoginScreen + AppScreen (bottom nav shell) + secondary screens
        self.screen_manager.add_widget(LoginScreen(name='login'))
        self.screen_manager.add_widget(AppScreen(name='app'))
        self.screen_manager.add_widget(ChannelsScreen(name='channels'))
        self.screen_manager.add_widget(LogsScreen(name='logs'))
        logger.debug("Screens added to ScreenManager")
        callbacks = {
            'on_login_success': self.on_login_success,  # website login done: navigate to AppScreen
            'on_print': self.on_print,
            'on_status': self.on_status,
            'on_progress': self.on_progress,
            'on_channel': self.on_channel,
            'on_drop': self.on_drop,
            'on_inventory': self.on_inventory,
            'on_channels': self.on_channels,
            'on_notify': self.on_notify,
            'on_login_required': self.on_login_required,  # saved token rejected while mining
            'on_drops': self.on_drops,  # every drop progressing on the watched channel
        }
        self.twitch_client = TwitchClient(self.settings, callbacks)
        logger.debug("TwitchClient created")
        if self.settings.oauth_token:
            # Saved token found — show app shell immediately, validate in background
            logger.debug("build(): saved token found → AppScreen + background validation")
            self.screen_manager.current = 'app'
            self._start_login_validation()
        else:
            logger.debug("build(): no saved token → LoginScreen")
            self.screen_manager.current = 'login'
        Window.bind(on_keyboard=self.on_key_back)
        logger.debug("build() complete")
        return self.screen_manager

    # --- Website login (OAuth implicit grant, see core/browser_login.py) ---

    def start_browser_login(self):
        """Open Twitch's login page: an in-app WebView on Android, the system browser elsewhere."""
        from core.browser_login import login_url
        from ui.webview_login import AndroidWebLogin, IS_ANDROID
        login_screen = self.screen_manager.get_screen('login')
        url = login_url()
        if IS_ANDROID:
            self.close_browser_login()
            self._web_login = AndroidWebLogin(
                url, self.finish_browser_login, bottom_margin=int(login_screen.cancel_area_height)
            )
            self._web_login.open()
            login_screen.set_browser_open(True)
        else:
            import webbrowser
            webbrowser.open(url)
            login_screen.set_login_status(
                "Log in in your browser, then paste the address it ends on "
                "(https://www.twitch.tv/#access_token=...) below."
            )
            login_screen.show_paste_field()

    def close_browser_login(self):
        web_login = getattr(self, '_web_login', None)
        if web_login is not None:
            web_login.close()
            self._web_login = None
        self.screen_manager.get_screen('login').set_browser_open(False)

    def finish_browser_login(self, token: str):
        """Called with the access token captured from Twitch's post-login redirect."""
        self._web_login = None
        login_screen = self.screen_manager.get_screen('login')
        login_screen.set_browser_open(False)
        login_screen.set_login_status("Logging in\u2026")

        async def _finish():
            try:
                await self.twitch_client.login_with_token(token)
            except Exception as exc:
                logger.warning("finish_browser_login: %s", exc)
                self._update_ui(login_screen.set_login_status, f"Login failed: {exc}")

        asyncio.run_coroutine_threadsafe(_finish(), self.loop)

    def _start_login_validation(self):
        """Validate the saved token in background; fall back to the login screen if invalid."""
        logger.debug("_start_login_validation() — validating saved token")
        async def _validate():
            try:
                await self.twitch_client.login()
                logger.debug("_validate(): token OK — scheduling start_mining()")
                # Token valid — auto-start mining so inventory is fetched immediately
                Clock.schedule_once(lambda dt: self.start_mining())
            except Exception as e:
                logger.warning("_validate(): token invalid (%s) — back to the login screen", e)
                # Token invalid or expired — switch to login screen and start fresh
                Clock.schedule_once(lambda dt: self._switch_to_login())

        asyncio.run_coroutine_threadsafe(_validate(), self.loop)

    def _switch_to_login(self):
        logger.debug("_switch_to_login() called")
        self.screen_manager.current = 'login'

    def on_key_back(self, window, key, *args):
        if key == 27:  # Android back button / Escape
            current = self.screen_manager.current
            logger.debug("on_key_back: back pressed on screen=%r", current)
            if current in ('channels', 'logs'):
                self.screen_manager.current = 'app'
                return True  # Consumed — don't exit
            if current == 'login' and getattr(self, '_web_login', None) is not None:
                self.close_browser_login()
                return True
            # On 'app' or 'login', allow default (exit) behaviour
        return False

    def _update_ui(self, func, *args):
        Clock.schedule_once(lambda dt: func(*args))

    def _update_ui_latest(self, func, *args):
        """
        Like _update_ui, for idempotent screen refreshes: only the newest call per
        function runs. While the app is in the background Kivy's clock is paused and
        the miner keeps reporting; without this every queued refresh would re-render
        the screens one after another on resume.
        """
        with self._ui_lock:
            already_scheduled = func in self._ui_pending
            self._ui_pending[func] = args
        if not already_scheduled:
            Clock.schedule_once(lambda dt: self._run_latest(func))

    def _run_latest(self, func):
        with self._ui_lock:
            args = self._ui_pending.pop(func, None)
        if args is not None:
            func(*args)

    def on_pause(self):
        # Keep running in the background: the miner lives on its own thread and
        # MiningService keeps the process at foreground priority.
        logger.info("on_pause() — app in background, mining continues")
        return True

    def on_resume(self):
        logger.info("on_resume() — app back in the foreground")

    # --- Login callbacks ---

    def on_login_success(self):
        """Called by TwitchClient once a website login is validated; navigate to AppScreen."""
        logger.info("on_login_success: navigating to AppScreen and starting mining")
        def _navigate_and_start(dt):
            self.screen_manager.current = 'app'
            self.start_mining()
        Clock.schedule_once(_navigate_and_start)

    # --- Mining state callbacks ---

    def _append_log(self, message):
        """Buffer a message and show it on the Logs screen (thread-safe)."""
        self.logs.append(message)
        if len(self.logs) > 500:
            self.logs.pop(0)
        # Android-specific: always buffer — LogsScreen shows all messages whenever entered
        if self.screen_manager is not None:
            self._update_ui(self.screen_manager.get_screen('logs').add_log, message)

    def on_print(self, message):
        logger.info(message)
        self._append_log(message)
        # Surface login errors on the LoginScreen so the user can see why login failed.
        if 'Login failed' in message or 'Login required' in message:
            short = message[:100] + '\u2026' if len(message) > 100 else message
            self._update_ui(
                self.screen_manager.get_screen('login').set_login_status, short
            )

    def on_status(self, status):
        logger.debug("on_status: %r", status)
        self._update_ui_latest(self.screen_manager.get_screen('app').update_status, status)
        # Android-specific: mirror status in persistent notification
        self.fg_service.set_status(status)

    def on_progress(self, current, total):
        self._update_ui(self.screen_manager.get_screen('app').update_progress, current, total)
        # Android-specific: update minutes in notification
        self.fg_service.update_progress(current, total)

    def on_channel(self, channel_name):
        self._update_ui_latest(self.screen_manager.get_screen('app').update_channel, channel_name)
        self.fg_service.set_channel(channel_name)

    def on_drop(self, drop):
        # The Main tab and the notification are driven by on_drops (every drop being
        # mined); TwitchClient.update_drop() always follows this with on_drops.
        pass

    def on_drops(self, drops):
        """Every drop currently progressing on the watched channel (can be several)."""
        drops = list(drops or [])
        self._update_ui_latest(self.screen_manager.get_screen('app').update_drops, drops)
        summary = []
        for drop in drops:
            try:
                game_name = drop.campaign.game.name
            except Exception:
                game_name = ''
            summary.append((game_name, drop.name, drop.current_minutes, drop.required_minutes))
        self.fg_service.set_drops(summary)
        # the Channels screen shows which drops each channel progresses: keep it current
        if self.screen_manager.current == 'channels' and self.twitch_client is not None:
            self._update_ui_latest(
                self.screen_manager.get_screen('channels').update_channels,
                dict(self.twitch_client.channels),
            )

    def run_in_miner(self, func, *args):
        """Run func(*args) on the mining event loop thread (thread-safe, from the UI)."""
        self.loop.call_soon_threadsafe(func, *args)

    def set_campaign_paused(self, campaign_id: str, paused: bool):
        if self.twitch_client is not None:
            self.run_in_miner(self.twitch_client.set_campaign_paused, campaign_id, paused)

    def set_excluded_games(self, games):
        """Replace the game exclusion list (Settings tab) and re-evaluate what to mine."""
        self.settings.exclude = set(games)
        self.settings.save()
        if self.twitch_client is not None:
            self.run_in_miner(self.twitch_client.request_games_update)

    def on_inventory(self, inventory):
        logger.debug("on_inventory: %d campaigns", len(inventory) if inventory else 0)
        # Snapshot: the mining thread keeps mutating the live list while the UI renders it
        snapshot = list(inventory) if inventory else []
        self._update_ui_latest(self.screen_manager.get_screen('app').update_inventory, snapshot)

    def on_channels(self, channels):
        logger.debug("on_channels: %d channels", len(channels) if channels else 0)
        # Snapshot taken on the mining thread: iterating the live dict on the UI thread
        # while the miner adds/removes channels raises "RuntimeError: dictionary changed
        # size during iteration", which kills the Kivy main loop (= app crash).
        snapshot = dict(channels) if channels else {}
        self._update_ui_latest(self.screen_manager.get_screen('channels').update_channels, snapshot)

    def on_login_required(self):
        """The saved token was rejected while mining: go back to the login screen."""
        logger.warning("on_login_required: token rejected — back to login")
        def _relogin(dt):
            self.fg_service.stop_mining()
            self.settings.oauth_token = ""
            self.settings.save()
            self._switch_to_login()
        Clock.schedule_once(_relogin)

    def on_notify(self, title, message):
        logger.debug("on_notify: title=%r msg=%r", title, message)
        # Android-specific: KivyMD 2.x — MDSnackbarText must be passed as child widget
        t = f"{title}: {message}"
        Clock.schedule_once(lambda dt: MDSnackbar(MDSnackbarText(text=t)).open())

    def start_mining(self):
        logger.info("start_mining() called (running=%s)", self.twitch_client._running if self.twitch_client else 'N/A')
        if self.twitch_client and not self.twitch_client._running:
            asyncio.run_coroutine_threadsafe(self.twitch_client.start(), self.loop)
            self.fg_service.start_mining()  # Android-specific: start foreground service + wake lock

    def stop_mining(self):
        logger.info("stop_mining() called (running=%s)", self.twitch_client._running if self.twitch_client else 'N/A')
        if self.twitch_client and self.twitch_client._running:
            asyncio.run_coroutine_threadsafe(self.twitch_client.stop(), self.loop)
            self.fg_service.stop_mining()  # Android-specific: release wake lock + update notification

    def logout(self):
        logger.info("logout() called")
        self.stop_mining()
        self.settings.oauth_token = ""
        self.settings.save()
        self.screen_manager.current = 'login'
        # forget the Twitch website session too, so another account can log in
        from ui.webview_login import clear_web_session
        clear_web_session()

    def on_start(self):
        """Request runtime permissions and set up foreground service / wake lock."""
        logger.info("on_start() — app is running")
        try:
            from android.permissions import request_permissions, Permission  # type: ignore[import]
            perms = [Permission.POST_NOTIFICATIONS] if hasattr(Permission, 'POST_NOTIFICATIONS') else []
            if perms:
                request_permissions(perms)
        except ImportError:
            pass  # Not running on Android

        # Android-specific: set up persistent notification channel + wake-lock manager
        self.fg_service.setup()
        # Ask the user to exempt us from battery optimisation (one-time dialog)
        self.fg_service.request_battery_exemption()
        # Lock screen to portrait orientation so the app looks correct on all devices.
        # This complements android.orientation = portrait in buildozer.spec.
        try:
            from jnius import autoclass  # type: ignore[import]
            PythonActivity = autoclass('org.kivy.android.PythonActivity')
            ActivityInfo = autoclass('android.content.pm.ActivityInfo')
            PythonActivity.mActivity.setRequestedOrientation(
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            )
            logger.debug("on_start: portrait orientation locked via pyjnius")
        except Exception as e:
            logger.warning("on_start: could not lock portrait orientation: %s", e)

    def on_stop(self):
        logger.info("on_stop() — shutting down")
        # Android-specific: release wake lock and cancel notification immediately
        self.fg_service.shutdown()
        # Android-specific: schedule a clean shutdown coroutine on the event loop.
        async def _stop_then_halt():
            if self.twitch_client:
                await self.twitch_client.stop()
            self.settings.save()
            self.loop.stop()

        asyncio.run_coroutine_threadsafe(_stop_then_halt(), self.loop)
        self.async_thread.join(timeout=3)  # Keep under Android ANR watchdog threshold
        if self.async_thread.is_alive():
            logger.warning("on_stop: async thread did not exit cleanly within timeout")


def main():
    TwitchDropsMinerApp().run()


if __name__ == '__main__':
    main()
