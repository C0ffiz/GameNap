"""UI Screens for TwitchDropsMiner Android - KivyMD 2.0"""
import logging
import re
from kivy.clock import Clock
from kivy.uix.screenmanager import Screen
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.button import Button
from kivy.uix.scrollview import ScrollView
from kivy.metrics import dp, sp
from kivymd.uix.boxlayout import MDBoxLayout
from kivymd.uix.card import MDCard
from kivymd.uix.label import MDLabel
from kivymd.uix.appbar import MDTopAppBar, MDTopAppBarTitle, MDTopAppBarLeadingButtonContainer, MDTopAppBarTrailingButtonContainer, MDActionTopAppBarButton
from kivymd.uix.list import MDList, MDListItem, MDListItemHeadlineText, MDListItemSupportingText
from kivymd.uix.navigationbar import MDNavigationBar, MDNavigationItem, MDNavigationItemIcon, MDNavigationItemLabel
from kivymd.uix.progressindicator import MDLinearProgressIndicator
from kivymd.uix.screen import MDScreen
from kivymd.uix.screenmanager import MDScreenManager
from kivymd.uix.selectioncontrol import MDSwitch
from kivymd.uix.button import MDIconButton
from kivymd.uix.dialog import (
    MDDialog, MDDialogHeadlineText, MDDialogContentContainer, MDDialogButtonContainer,
)
from kivymd.uix.textfield import MDTextField, MDTextFieldHintText
from kivymd.uix.list import MDListItemTertiaryText, MDListItemLeadingIcon
from kivy.uix.behaviors import ButtonBehavior
from kivy.uix.image import AsyncImage
from kivy.uix.widget import Widget

logger = logging.getLogger("TwitchDrops.UI")

# Status badge colours (RGBA)
_GREEN = (0.18, 0.62, 0.34, 1)
_BLUE = (0.20, 0.45, 0.85, 1)
_GREY = (0.40, 0.40, 0.45, 1)
_ORANGE = (0.85, 0.50, 0.12, 1)
_PURPLE = (0.55, 0.30, 0.90, 1)


def wrap_label(text: str, **kwargs) -> MDLabel:
    """MDLabel that wraps to its width and grows in height to fit the text."""
    label = MDLabel(text=text, adaptive_height=True, **kwargs)
    label.bind(width=lambda inst, width: setattr(inst, "text_size", (width, None)))
    return label


def badge(text: str, color):
    """Small coloured status pill (plain Kivy Label + canvas: cheap and always coloured)."""
    from kivy.graphics import Color, RoundedRectangle
    from kivy.uix.label import Label
    label = Label(
        text=text, bold=True, font_size=sp(11), color=(1, 1, 1, 1),
        size_hint=(None, None), padding=(dp(6), dp(2)),
    )
    label.bind(texture_size=lambda inst, ts: setattr(inst, 'size', (ts[0], ts[1])))
    with label.canvas.before:
        Color(*color)
        rect = RoundedRectangle(radius=[dp(4)])
    label.bind(pos=lambda inst, v: setattr(rect, 'pos', v), size=lambda inst, v: setattr(rect, 'size', v))
    return label


def fmt_dt(dt) -> str:
    """Local, compact date/time (e.g. '18 Dec 14:00')."""
    try:
        return dt.astimezone().strftime("%d %b %H:%M")
    except Exception:
        return "?"


def boxart_url(url: str, width: int = 144, height: int = 192) -> str:
    """Twitch box art URLs accept a -<w>x<h> size suffix; request a small one."""
    if not url:
        return ""
    return re.sub(r"(\.(?:jpg|jpeg|png))$", f"-{width}x{height}\\1", url, flags=re.I)


_BTN_PURPLE = (0.40, 0.18, 0.72, 1)
_BTN_DARK = (0.22, 0.20, 0.27, 1)


def small_button(text: str, callback, *, active: bool = False, expand: bool = False) -> Button:
    """
    Plain Kivy button: much cheaper to build than KivyMD's MDButton (which also
    mis-sized itself on some phones) and sized to its text unless expand=True.
    """
    btn = Button(
        text=text, size_hint=(1 if expand else None, None), height=dp(38),
        background_normal='', background_down='',
        background_color=_BTN_PURPLE if active else _BTN_DARK,
        color=(1, 1, 1, 1), font_size=sp(14), padding=(dp(14), 0),
    )
    if not expand:
        btn.bind(texture_size=lambda b, ts: setattr(b, 'width', ts[0] + dp(28)))
    btn.bind(on_release=callback)
    return btn


def image_or_icon(url: str, size, icon: str):
    """
    Remote image over a placeholder icon: the icon stays visible while loading,
    when the URL is empty or when the download fails.
    """
    from kivy.uix.relativelayout import RelativeLayout
    from kivymd.uix.label import MDIcon
    box = RelativeLayout(size_hint=(None, None), size=size)
    box.add_widget(MDIcon(icon=icon, pos_hint={"center_x": .5, "center_y": .5}, theme_text_color="Secondary"))
    if url:
        # hidden until the real image arrived (hides Kivy's loading/error images)
        image = AsyncImage(source=url, fit_mode="contain", opacity=0)
        image.bind(on_load=lambda inst, *a: setattr(inst, "opacity", 1))
        image.bind(on_error=lambda inst, *a: setattr(inst, "opacity", 0))
        box.add_widget(image)
    return box


def drop_rewards(drop) -> str:
    try:
        return drop.rewards_text() or drop.name
    except Exception:
        return getattr(drop, "name", "")


class BaseScreen(Screen):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.layout = BoxLayout(orientation='vertical')
        self.add_widget(self.layout)

    def add_toolbar(self, title, leading_icon=None, leading_callback=None):
        toolbar = MDTopAppBar()
        toolbar.add_widget(MDTopAppBarTitle(text=title))
        if leading_icon and leading_callback:
            leading = MDTopAppBarLeadingButtonContainer()
            btn = MDActionTopAppBarButton(icon=leading_icon)
            btn.bind(on_release=leading_callback)
            leading.add_widget(btn)
            toolbar.add_widget(leading)
        self.layout.add_widget(toolbar)
        return toolbar

    @property
    def app(self):
        from kivy.app import App
        return App.get_running_app()


class _NavItem(MDNavigationItem):
    """Helper: MDNavigationItem with icon + label pre-built (Python-only, no KV)."""

    def __init__(self, icon: str, text: str, **kwargs):
        super().__init__(**kwargs)
        self.add_widget(MDNavigationItemIcon(icon=icon))
        self.add_widget(MDNavigationItemLabel(text=text))


class TabScreen(MDScreen):
    """Base class for all MDNavigationBar tab screens.

    Provides the `app` property and a vertical BoxLayout (`self.layout`)
    into which subclasses add their content widgets.
    """

    @property
    def app(self):
        from kivy.app import App
        return App.get_running_app()

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.layout = BoxLayout(orientation='vertical')
        self.add_widget(self.layout)


class MainTabScreen(TabScreen):
    """Tab 1 — Mining status, active channel, drop progress, Start/Stop buttons."""

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        # Toolbar with trailing icons to open secondary screens
        toolbar = MDTopAppBar()
        toolbar.add_widget(MDTopAppBarTitle(text="TwitchDropsMiner"))
        trailing = MDTopAppBarTrailingButtonContainer()
        ch_btn = MDActionTopAppBarButton(icon="account-multiple")
        ch_btn.bind(on_release=lambda x: setattr(self.app.screen_manager, 'current', 'channels'))
        trailing.add_widget(ch_btn)
        log_btn = MDActionTopAppBarButton(icon="text-box-outline")
        log_btn.bind(on_release=lambda x: setattr(self.app.screen_manager, 'current', 'logs'))
        trailing.add_widget(log_btn)
        toolbar.add_widget(trailing)
        self.layout.add_widget(toolbar)

        scroll = ScrollView()
        content = BoxLayout(
            orientation='vertical', padding=dp(16), spacing=dp(16), size_hint_y=None
        )
        content.bind(minimum_height=content.setter('height'))

        # Status + channel card
        status_card = MDCard(
            orientation='vertical', padding=dp(16), spacing=dp(4),
            size_hint_y=None, height=dp(140)
        )
        status_card.add_widget(MDLabel(text="Status", font_style="Label", role="small"))
        self.status_label = MDLabel(text="Idle", size_hint_y=None, height=dp(32))
        status_card.add_widget(self.status_label)
        status_card.add_widget(MDLabel(text="Channel", font_style="Label", role="small"))
        self.channel_label = MDLabel(text="None", size_hint_y=None, height=dp(32))
        status_card.add_widget(self.channel_label)
        content.add_widget(status_card)

        # Drops being mined: every campaign the watched stream progresses (can be several)
        drop_card = MDCard(
            orientation='vertical', padding=dp(16), spacing=dp(8), size_hint_y=None,
        )
        drop_card.bind(minimum_height=drop_card.setter('height'))
        self.drops_title = MDLabel(
            text="Mining now", font_style="Label", role="small", adaptive_height=True
        )
        drop_card.add_widget(self.drops_title)
        self.drops_box = MDBoxLayout(orientation='vertical', adaptive_height=True, spacing=dp(12))
        drop_card.add_widget(self.drops_box)
        content.add_widget(drop_card)
        self.update_drops([])

        # Single mining toggle button — text synced with real mining state in on_enter()
        self._mining_btn = Button(
            text="Start Mining",
            size_hint=(1, None), height=dp(56),
            background_normal='', background_color=(0.80, 0.40, 0.56, 1),
            color=(1, 1, 1, 1), font_size=sp(16),
            on_release=self._toggle_mining
        )
        content.add_widget(self._mining_btn)

        scroll.add_widget(content)
        self.layout.add_widget(scroll)

    def on_enter(self, *args):
        logger.debug("MainTabScreen.on_enter")
        tc = self.app.twitch_client
        if tc is None:
            return
        self.update_drops(tc.get_active_drops())
        ch = tc.watching_channel.get_with_default(None)
        self.update_channel(ch.display_name if ch else "")
        self._set_mining_btn(tc._running)  # sync toggle text with actual mining state

    def _set_mining_btn(self, running: bool):
        self._mining_btn.text = "Stop Mining" if running else "Start Mining"

    def _toggle_mining(self, *args):
        tc = self.app.twitch_client
        if tc is None:
            return
        if tc._running:
            self.app.stop_mining()
            self._set_mining_btn(False)
        else:
            self.app.start_mining()
            self._set_mining_btn(True)

    def update_status(self, status: str):
        self.status_label.text = status
        tc = self.app.twitch_client
        if tc is not None:
            self._set_mining_btn(tc._running)

    def update_channel(self, channel_name: str):
        self.channel_label.text = channel_name or "None"

    def update_drop(self, drop):
        self.update_drops([drop] if drop else [])

    def update_drops(self, drops):
        """Show every drop progressing on the watched channel, each with its progress."""
        self.drops_box.clear_widgets()
        drops = list(drops or [])
        self.drops_title.text = (
            f"Mining now \u2014 {len(drops)} drops in parallel" if len(drops) > 1 else "Mining now"
        )
        if not drops:
            self.drops_box.add_widget(wrap_label("No active drop", theme_text_color="Secondary"))
            return
        for drop in drops:
            row = MDBoxLayout(orientation='vertical', adaptive_height=True, spacing=dp(4))
            try:
                game = drop.campaign.game.name
            except Exception:
                game = ""
            row.add_widget(wrap_label(
                f"[b]{drop_rewards(drop)}[/b]", markup=True, font_style="Body", role="large"
            ))
            row.add_widget(wrap_label(
                f"{game} \u2022 {drop.campaign.name}", font_style="Body", role="small",
                theme_text_color="Secondary",
            ))
            total = drop.required_minutes
            current = min(drop.current_minutes, total) if total else 0
            row.add_widget(MDLinearProgressIndicator(
                size_hint_y=None, height=dp(6), value=(current / total * 100) if total else 0
            ))
            remaining = max(total - current, 0)
            row.add_widget(wrap_label(
                f"{current}/{total} min \u2022 {remaining} min left", font_style="Label", role="small",
                theme_text_color="Secondary",
            ))
            self.drops_box.add_widget(row)

    def update_progress(self, current: int, total: int):
        pass  # progress is rendered per drop by update_drops()


class CampaignCard(MDCard):
    """
    One drop campaign: game cover, name, dates, status, progress, actions;
    tap to show every drop with its rewards and progress.
    """

    def __init__(self, campaign, *, paused: bool, expanded: bool, screen, **kwargs):
        super().__init__(
            orientation='vertical', padding=dp(12), spacing=dp(8), size_hint_y=None, **kwargs
        )
        self.bind(minimum_height=self.setter('height'))
        self.campaign = campaign
        self._screen = screen

        top = MDBoxLayout(orientation='horizontal', spacing=dp(12), adaptive_height=True)
        top.add_widget(image_or_icon(
            boxart_url(getattr(campaign, "image_url", "")), (dp(66), dp(88)), "gamepad-variant-outline"
        ))
        info = MDBoxLayout(orientation='vertical', adaptive_height=True, spacing=dp(3))
        info.add_widget(wrap_label(f"[b]{campaign.name}[/b]", markup=True, font_style="Body", role="large"))
        info.add_widget(wrap_label(campaign.game.name, font_style="Body", role="small", theme_text_color="Secondary"))
        badges = MDBoxLayout(orientation='horizontal', adaptive_height=True, spacing=dp(4))
        for text, color in self._badges(campaign, paused):
            badges.add_widget(badge(text, color))
        badges.add_widget(Widget())
        info.add_widget(badges)
        info.add_widget(wrap_label(
            f"{fmt_dt(campaign.starts_at)} \u2013 {fmt_dt(campaign.ends_at)}",
            font_style="Label", role="medium", theme_text_color="Secondary",
        ))
        top.add_widget(info)
        self.add_widget(top)

        total = campaign.total_drops
        claimed = campaign.claimed_drops
        self.add_widget(MDLinearProgressIndicator(
            size_hint_y=None, height=dp(6), value=campaign.progress * 100 if total else 0
        ))
        self.add_widget(wrap_label(
            f"{claimed}/{total} drops claimed \u2022 {int(campaign.progress * 100)}% \u2022 "
            f"{'tap to hide' if expanded else 'tap for drops & rewards'}",
            font_style="Label", role="small", theme_text_color="Secondary",
        ))

        actions = MDBoxLayout(orientation='horizontal', adaptive_height=True, spacing=dp(8))
        if not campaign.linked and getattr(campaign, "link_url", ""):
            actions.add_widget(self._button("link-variant", "Link account", self._open_link))
        if campaign.linked and campaign.active and not campaign.finished:
            if paused:
                actions.add_widget(self._button("play", "Resume", lambda *a: screen.set_paused(campaign, False), filled=True))
            else:
                actions.add_widget(self._button("pause", "Pause", lambda *a: screen.set_paused(campaign, True)))
        if actions.children:
            actions.add_widget(Widget())
            self.add_widget(actions)

        if expanded:
            self.add_widget(self._drops_details(campaign))

    @staticmethod
    def _badges(campaign, paused: bool):
        if campaign.finished:
            yield "COMPLETED", _GREY
        elif campaign.active:
            yield "ACTIVE NOW", _GREEN
        elif campaign.upcoming:
            yield "UPCOMING", _BLUE
        else:
            yield "EXPIRED", _GREY
        if campaign.linked:
            yield "LINKED", _PURPLE
        else:
            yield "NOT LINKED", _ORANGE
        if paused:
            yield "PAUSED", _ORANGE

    @staticmethod
    def _button(icon: str, text: str, callback, filled: bool = False) -> Button:
        return small_button(text, callback, active=filled)

    def _open_link(self, *args):
        import webbrowser
        webbrowser.open(self.campaign.link_url)

    def _drops_details(self, campaign) -> MDBoxLayout:
        box = MDBoxLayout(orientation='vertical', adaptive_height=True, spacing=dp(10), padding=(0, dp(4)))
        for drop in sorted(campaign.drops, key=lambda d: (d.required_minutes, d.starts_at)):
            row = MDBoxLayout(orientation='horizontal', adaptive_height=True, spacing=dp(10))
            image_url = drop.benefits[0].image_url if drop.benefits else ""
            row.add_widget(image_or_icon(image_url, (dp(40), dp(40)), "gift-outline"))
            col = MDBoxLayout(orientation='vertical', adaptive_height=True, spacing=dp(2))
            col.add_widget(wrap_label(f"[b]{drop_rewards(drop)}[/b]", markup=True, font_style="Body", role="medium"))
            total = drop.required_minutes
            current = min(drop.current_minutes, total) if total else 0
            if drop.is_claimed:
                state = "Claimed"
            elif drop.can_claim:
                state = "Ready to claim"
            elif not drop.preconditions_met:
                state = "Locked \u2014 requires a previous drop"
            else:
                state = f"{current}/{total} min watched"
            details = f"{total} min required \u2022 {state}"
            if (drop.starts_at, drop.ends_at) != (campaign.starts_at, campaign.ends_at):
                details += f"\n{fmt_dt(drop.starts_at)} \u2013 {fmt_dt(drop.ends_at)}"
            col.add_widget(wrap_label(details, font_style="Label", role="small", theme_text_color="Secondary"))
            if total and not drop.is_claimed:
                col.add_widget(MDLinearProgressIndicator(
                    size_hint_y=None, height=dp(4), value=current / total * 100
                ))
            row.add_widget(col)
            box.add_widget(row)
        exclude = self._button(
            "cancel", f"Never mine {self.campaign.game.name}",
            lambda *a: self._screen.exclude_game(self.campaign.game.name),
        )
        box.add_widget(exclude)
        return box

    def on_release(self, *args):
        self._screen.toggle_expanded(self.campaign)


class InventoryTabScreen(TabScreen):
    """Tab 2 — Drop campaigns with filters, details, per-campaign pause."""

    FILTERS = (
        ("linked", "Linked", "link-variant"),
        ("active", "Active now", "play-circle-outline"),
        ("upcoming", "Upcoming", "calendar-clock"),
    )

    PAGE_SIZE = 20  # cards built per page: building all of them froze the UI for seconds

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self._inventory: list = []
        self._expanded: set[str] = set()
        self._dirty = False
        self._limit = self.PAGE_SIZE
        toolbar = MDTopAppBar()
        toolbar.add_widget(MDTopAppBarTitle(text="Inventory"))
        self.layout.add_widget(toolbar)
        self.chips = MDBoxLayout(
            orientation='horizontal', adaptive_height=True, spacing=dp(6),
            padding=(dp(12), dp(8), dp(12), 0),
        )
        self.layout.add_widget(self.chips)
        self.count_label = MDLabel(
            text="", adaptive_height=True, padding=(dp(16), dp(4)),
            font_style="Label", role="small", theme_text_color="Secondary",
        )
        self.layout.add_widget(self.count_label)
        scroll = ScrollView()
        self.list_view = MDBoxLayout(
            orientation='vertical', adaptive_height=True, spacing=dp(10),
            padding=(dp(12), dp(4), dp(12), dp(16)),
        )
        scroll.add_widget(self.list_view)
        self.layout.add_widget(scroll)
        Clock.schedule_once(lambda dt: self._build_chips())

    # ---- filters ----
    def _filters(self) -> set:
        settings = getattr(self.app, "settings", None)
        return set(getattr(settings, "inventory_filters", set()) or set()) if settings else set()

    def _build_chips(self):
        self.chips.clear_widgets()
        active = self._filters()
        for key, text, icon in self.FILTERS:
            label = ("\u2713 " + text) if key in active else text
            self.chips.add_widget(small_button(
                label, lambda inst, k=key: self._toggle_filter(k), active=key in active, expand=True,
            ))

    def _toggle_filter(self, key: str):
        filters = self._filters()
        filters ^= {key}
        self.app.settings.inventory_filters = filters
        self.app.settings.save()
        self._limit = self.PAGE_SIZE
        self._build_chips()
        self._render()

    def _matches(self, campaign, filters: set) -> bool:
        if "linked" in filters and not campaign.linked:
            return False
        wanted_status = filters & {"active", "upcoming"}
        if wanted_status:
            return ("active" in wanted_status and campaign.active) or (
                "upcoming" in wanted_status and campaign.upcoming
            )
        return True

    # ---- actions (called by CampaignCard) ----
    def toggle_expanded(self, campaign):
        self._expanded ^= {campaign.id}
        self._render()

    def set_paused(self, campaign, paused: bool):
        self.app.set_campaign_paused(campaign.id, paused)
        # the setting is written on the miner thread; reflect it immediately here
        current = set(self.app.settings.paused_campaigns)
        current = current | {campaign.id} if paused else current - {campaign.id}
        self.app.settings.paused_campaigns = current
        self._render()

    def exclude_game(self, game_name: str):
        self.app.set_excluded_games(set(self.app.settings.exclude) | {game_name})
        self.app.on_notify("Excluded", f"{game_name} won't be mined (Settings to undo)")
        self._render()

    # ---- rendering ----
    def on_enter(self, *args):
        logger.debug("InventoryTabScreen.on_enter")
        tc = self.app.twitch_client
        if tc is None:
            return
        self._build_chips()
        self.update_inventory(list(tc.inventory))

    def update_inventory(self, inventory):
        logger.debug("update_inventory: %d campaigns", len(inventory) if inventory else 0)
        self._inventory = list(inventory or [])
        # building the cards is costly: only render while this tab is visible
        if self.manager is not None and self.manager.current != self.name:
            self._dirty = True
            return
        self._render()

    def on_pre_enter(self, *args):
        if self._dirty:
            self._dirty = False
            self._render()

    def _render(self):
        self.list_view.clear_widgets()
        filters = self._filters()
        settings = self.app.settings
        paused = set(getattr(settings, "paused_campaigns", set()) or set())
        excluded = set(getattr(settings, "exclude", set()) or set())
        shown = [c for c in self._inventory if self._matches(c, filters)]
        # what can be mined first: linked + active, then linked, then the rest
        shown.sort(key=lambda c: (not c.linked, not c.active))
        self.count_label.text = (
            f"Showing {len(shown)} of {len(self._inventory)} campaigns"
            + (f" \u2022 {len(excluded)} excluded games" if excluded else "")
        )
        if not shown:
            self.list_view.add_widget(wrap_label(
                "No campaigns match the selected filters" if self._inventory else "No campaigns available",
                halign="center", theme_text_color="Secondary",
            ))
            return
        for campaign in shown[:self._limit]:
            self.list_view.add_widget(CampaignCard(
                campaign, paused=campaign.id in paused,
                expanded=campaign.id in self._expanded, screen=self,
            ))
        remaining = len(shown) - self._limit
        if remaining > 0:
            self.list_view.add_widget(small_button(
                f"Show {min(remaining, self.PAGE_SIZE)} more ({remaining} left)",
                lambda *a: self._show_more(), expand=True,
            ))

    def _show_more(self):
        self._limit += self.PAGE_SIZE
        self._render()


class SettingsTabScreen(TabScreen):
    """Tab 3 — Auto-claim + notifications toggles, account info, logout."""

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        toolbar = MDTopAppBar()
        toolbar.add_widget(MDTopAppBarTitle(text="Settings"))
        self.layout.add_widget(toolbar)

        scroll = ScrollView()
        content = BoxLayout(
            orientation='vertical', padding=dp(16), spacing=dp(16), size_hint_y=None
        )
        content.bind(minimum_height=content.setter('height'))

        self.username_label = MDLabel(
            text="Not logged in", halign="center", size_hint_y=None, height=dp(40)
        )
        content.add_widget(self.username_label)

        auto_claim_row = BoxLayout(size_hint_y=None, height=dp(50))
        auto_claim_row.add_widget(MDLabel(text="Auto Claim Drops"))
        self.auto_claim_switch = MDSwitch()
        self.auto_claim_switch.bind(active=self._on_auto_claim_change)
        auto_claim_row.add_widget(self.auto_claim_switch)
        content.add_widget(auto_claim_row)

        badges_row = BoxLayout(size_hint_y=None, height=dp(50))
        badges_row.add_widget(MDLabel(text="Mine badge & emote drops"))
        self.badges_switch = MDSwitch()
        self.badges_switch.bind(active=self._on_badges_change)
        badges_row.add_widget(self.badges_switch)
        content.add_widget(badges_row)

        notif_row = BoxLayout(size_hint_y=None, height=dp(50))
        notif_row.add_widget(MDLabel(text="Notifications"))
        self.notif_switch = MDSwitch()
        self.notif_switch.bind(active=self._on_notifications_change)
        notif_row.add_widget(self.notif_switch)
        content.add_widget(notif_row)

        # Game exclusion list (settings.exclude): campaigns of these games are never mined
        content.add_widget(MDLabel(
            text="Excluded games", font_style="Title", role="small", adaptive_height=True
        ))
        content.add_widget(wrap_label(
            "Drops of these games are never mined. Add from your inventory or type a name.",
            font_style="Body", role="small", theme_text_color="Secondary",
        ))
        self.exclude_box = MDBoxLayout(orientation='vertical', adaptive_height=True, spacing=dp(2))
        content.add_widget(self.exclude_box)
        add_row = MDBoxLayout(orientation='horizontal', adaptive_height=True, spacing=dp(8))
        self.exclude_field = MDTextField(MDTextFieldHintText(text="Game name"), mode="outlined")
        add_row.add_widget(self.exclude_field)
        add_btn = MDIconButton(icon="plus", style="filled", pos_hint={"center_y": .5})
        add_btn.bind(on_release=lambda *a: self._add_typed_game())
        add_row.add_widget(add_btn)
        content.add_widget(add_row)
        content.add_widget(small_button("Pick from inventory", lambda *a: self._open_game_picker()))

        # Developer testing: the token lets an automated test session run the engine on this
        # account (stored as a network secret of the cloud environment, see CLAUDE.md)
        content.add_widget(small_button(
            "Copy session token (developer testing)", lambda *a: self._copy_token(), expand=True,
        ))

        logout_btn = Button(
            text="Logout",
            size_hint=(1, None), height=dp(52),
            background_normal='', background_color=(0.50, 0.10, 0.10, 1),
            color=(1, 1, 1, 1), font_size=sp(16),
            on_release=lambda x: self.app.logout()
        )
        content.add_widget(logout_btn)

        scroll.add_widget(content)
        self.layout.add_widget(scroll)
        self._loading = False  # guard: skip save() during programmatic switch sync

    def on_enter(self, *args):
        # Android-specific: read settings here not in __init__ to avoid None app at construction
        logger.debug("SettingsTabScreen.on_enter")
        self._loading = True
        settings = self.app.settings
        username = getattr(settings, 'username', '') or ''
        self.username_label.text = f"Logged in as: {username}" if username else "Not logged in"
        self.auto_claim_switch.active = getattr(settings, 'auto_claim', True)
        self.notif_switch.active = getattr(settings, 'notifications_enabled', True)
        self.badges_switch.active = getattr(settings, 'enable_badges_emotes', False)
        self._loading = False
        self._refresh_excluded()

    def _copy_token(self):
        from kivy.core.clipboard import Clipboard
        token = getattr(self.app.settings, 'oauth_token', '') or ''
        if not token:
            self.app.on_notify("Token", "Not logged in")
            return
        Clipboard.copy(f"OAuth {token}")
        self.app.on_notify("Token", "Copied. Anyone with it can use this Twitch account: keep it private")

    # ---- game exclusion list ----
    def _refresh_excluded(self):
        self.exclude_box.clear_widgets()
        games = sorted(getattr(self.app.settings, 'exclude', set()) or set(), key=str.lower)
        if not games:
            self.exclude_box.add_widget(wrap_label(
                "No excluded games", font_style="Body", role="medium", theme_text_color="Secondary"
            ))
            return
        for game in games:
            row = MDBoxLayout(orientation='horizontal', adaptive_height=True, spacing=dp(8))
            row.add_widget(wrap_label(game, font_style="Body", role="large", pos_hint={"center_y": .5}))
            remove = MDIconButton(icon="close", pos_hint={"center_y": .5})
            remove.bind(on_release=lambda inst, g=game: self._set_excluded(
                set(self.app.settings.exclude) - {g}
            ))
            row.add_widget(remove)
            self.exclude_box.add_widget(row)

    def _set_excluded(self, games):
        self.app.set_excluded_games(games)
        self._refresh_excluded()

    def _add_typed_game(self):
        name = self.exclude_field.text.strip()
        if not name:
            return
        # match the inventory's spelling when possible (exclusion compares exact names)
        tc = self.app.twitch_client
        for campaign in (list(tc.inventory) if tc else []):
            if campaign.game.name.lower() == name.lower():
                name = campaign.game.name
                break
        self.exclude_field.text = ""
        self._set_excluded(set(self.app.settings.exclude) | {name})

    def _open_game_picker(self):
        tc = self.app.twitch_client
        excluded = set(self.app.settings.exclude)
        games = sorted(
            {c.game.name for c in (list(tc.inventory) if tc else [])} - excluded, key=str.lower
        )
        game_list = MDList()
        dialog = None

        def pick(game):
            self._set_excluded(set(self.app.settings.exclude) | {game})
            dialog.dismiss()

        if not games:
            game_list.add_widget(wrap_label("No other games in your inventory", theme_text_color="Secondary"))
        for game in games:
            item = MDListItem(MDListItemHeadlineText(text=game))
            item.bind(on_release=lambda inst, g=game: pick(g))
            game_list.add_widget(item)
        scroll = ScrollView(size_hint_y=None, height=dp(320))
        scroll.add_widget(game_list)
        cancel = small_button("Cancel", lambda *a: None)
        dialog = MDDialog(
            MDDialogHeadlineText(text="Exclude a game"),
            MDDialogContentContainer(scroll, orientation="vertical"),
            MDDialogButtonContainer(Widget(), cancel, spacing=dp(8)),
        )
        cancel.bind(on_release=lambda *a: dialog.dismiss())
        dialog.open()

    def _on_auto_claim_change(self, instance, value):
        if self._loading:
            return
        self.app.settings.auto_claim = value
        self.app.settings.save()

    def _on_badges_change(self, instance, value):
        """Campaigns whose rewards are only Twitch badges/emotes (upstream default: off)."""
        if self._loading:
            return
        self.app.settings.enable_badges_emotes = value
        self.app.settings.save()
        if self.app.twitch_client is not None:
            self.app.run_in_miner(self.app.twitch_client.request_games_update)

    def _on_notifications_change(self, instance, value):
        if self._loading:
            return
        self.app.settings.notifications_enabled = value
        self.app.settings.save()


class HelpTabScreen(TabScreen):
    """Tab 4 — Static how-to text and app version info."""

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        toolbar = MDTopAppBar()
        toolbar.add_widget(MDTopAppBarTitle(text="Help"))
        self.layout.add_widget(toolbar)

        scroll = ScrollView()
        content = BoxLayout(
            orientation='vertical', padding=dp(16), spacing=dp(16), size_hint_y=None
        )
        content.bind(minimum_height=content.setter('height'))

        from core.version import __version__
        content.add_widget(MDLabel(
            text=f"TwitchDropsMiner Android v{__version__}",
            font_style="Title", role="large",
            halign="center", size_hint_y=None, height=dp(50)
        ))
        help_text = (
            "1. Log in: tap \"Log in with Twitch\" and sign in on Twitch's own page.\n\n"
            "2. Link your game accounts on twitch.tv/drops/campaigns. Only campaigns of "
            "linked accounts are mined.\n\n"
            "3. Mining starts automatically. Twitch counts watch time on one stream at a "
            "time, but every campaign that stream is eligible for progresses together: "
            "the Main tab lists all drops being mined.\n\n"
            "4. Inventory: filter by Linked / Active now / Upcoming, tap a campaign to see "
            "its drops, rewards and dates, and Pause or Resume it.\n\n"
            "5. Settings: exclude games you never want to mine; enable Auto Claim to "
            "collect drops automatically.\n\n"
            "6. Toolbar icons on the Main tab open the Channels list and the Logs. "
            "Tap a log line to copy it, or use the copy icon to copy everything."
        )
        content.add_widget(wrap_label(help_text))
        github_btn = Button(
            text="Open on GitHub",
            size_hint=(1, None), height=dp(52),
            background_normal='', background_color=(0.13, 0.13, 0.13, 1),
            color=(1, 1, 1, 1), font_size=sp(16),
            on_release=self._open_github
        )
        content.add_widget(github_btn)

        scroll.add_widget(content)
        self.layout.add_widget(scroll)

    def _open_github(self, *args):
        import webbrowser
        webbrowser.open("https://github.com/C0ffiz/TwitchDropsMiner-Android")


class LoginScreen(BaseScreen):
    """
    Login through Twitch's own website (OAuth implicit grant, core/browser_login.py).
    On Android the page opens in an in-app WebView above this screen, leaving the
    bottom bar (cancel_area_height) visible for the Cancel button.
    """

    cancel_area_height = dp(88)

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.add_toolbar("Login")

        scroll = ScrollView()
        content = MDBoxLayout(
            orientation='vertical', padding=dp(24), spacing=dp(16), adaptive_height=True
        )
        from kivy.uix.anchorlayout import AnchorLayout
        from kivy.uix.image import Image
        import os
        icon_box = AnchorLayout(size_hint_y=None, height=dp(112))
        icon_path = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "assets", "icon.png")
        if os.path.exists(icon_path):
            icon_box.add_widget(Image(source=icon_path, size_hint=(None, None), size=(dp(104), dp(104))))
        content.add_widget(icon_box)
        content.add_widget(MDLabel(
            text="TwitchDropsMiner", font_style="Display", role="small",
            halign="center", adaptive_height=True,
        ))
        content.add_widget(wrap_label(
            "Log in with your Twitch account to start mining drops.\n\n"
            "The login happens on Twitch's own page: your password is never seen by "
            "this app, which only keeps the session token Twitch gives back.",
            halign="center",
        ))
        self.login_btn = Button(
            text="Log in with Twitch",
            size_hint=(1, None), height=dp(56),
            background_normal='', background_color=(0.40, 0.18, 0.72, 1),
            color=(1, 1, 1, 1), font_size=sp(16),
            on_release=lambda *a: self.app.start_browser_login(),
        )
        content.add_widget(self.login_btn)
        # Desktop only: the system browser can't hand the token back, so paste the final URL
        self.paste_box = MDBoxLayout(orientation='horizontal', adaptive_height=True, spacing=dp(8))
        self.paste_field = MDTextField(MDTextFieldHintText(text="https://www.twitch.tv/#access_token=..."), mode="outlined")
        self.paste_box.add_widget(self.paste_field)
        paste_ok = MDIconButton(icon="check", style="filled", pos_hint={"center_y": .5})
        paste_ok.bind(on_release=lambda *a: self._submit_pasted_url())
        self.paste_box.add_widget(paste_ok)
        self.paste_box.opacity = 0
        self.paste_box.disabled = True
        content.add_widget(self.paste_box)
        self.status_label = wrap_label("", halign="center", theme_text_color="Secondary")
        content.add_widget(self.status_label)
        scroll.add_widget(content)
        self.layout.add_widget(scroll)

        # Bottom bar that stays visible under the login WebView
        self.cancel_bar = MDBoxLayout(
            orientation='horizontal', size_hint_y=None, height=self.cancel_area_height,
            padding=(dp(16), dp(16)), spacing=dp(8),
        )
        self.cancel_bar.add_widget(wrap_label(
            "Logging in on twitch.tv\u2026", pos_hint={"center_y": .5}, theme_text_color="Secondary",
        ))
        cancel = small_button("Cancel", lambda *a: self.app.close_browser_login())
        cancel.pos_hint = {"center_y": .5}
        self.cancel_bar.add_widget(cancel)
        self.cancel_bar.opacity = 0
        self.cancel_bar.disabled = True
        self.layout.add_widget(self.cancel_bar)

    def set_browser_open(self, is_open: bool):
        self.cancel_bar.opacity = 1 if is_open else 0
        self.cancel_bar.disabled = not is_open
        self.login_btn.disabled = is_open
        if is_open:
            self.status_label.text = ""

    def show_paste_field(self):
        self.paste_box.opacity = 1
        self.paste_box.disabled = False

    def _submit_pasted_url(self):
        from core.browser_login import extract_token
        token = extract_token(self.paste_field.text.strip())
        if not token:
            self.set_login_status("That address has no access token: it must start with "
                                  "https://www.twitch.tv/#access_token=")
            return
        self.paste_field.text = ""
        self.app.finish_browser_login(token)

    def set_login_status(self, message: str):
        """Update status label — called by main.py to surface login errors."""
        logger.debug("LoginScreen.set_login_status: %r", message)
        self.status_label.text = message


class ChannelsScreen(BaseScreen):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.add_toolbar("Channels", leading_icon="arrow-left", leading_callback=lambda x: setattr(self.manager, 'current', 'app'))
        scroll = ScrollView()
        self.list_view = MDList()
        scroll.add_widget(self.list_view)
        self.layout.add_widget(scroll)

    def on_enter(self, *args):
        # Android-specific: rebuild on enter in case user opens screen before push callback fires
        logger.debug("ChannelsScreen.on_enter")
        channels = dict(self.app.twitch_client.channels) if self.app.twitch_client else {}
        self.update_channels(channels)

    def update_channels(self, channels):
        # Android-specific: called by main.py on_channels when fetch completes; rebuilds list on main thread
        logger.debug("update_channels: %d channels", len(channels) if channels else 0)
        self.list_view.clear_widgets()
        if not channels:
            item = MDListItem()
            item.add_widget(MDListItemHeadlineText(text="No channels loaded"))
            self.list_view.add_widget(item)
            return
        tc = self.app.twitch_client
        watching = tc.watching_channel.get_with_default(None) if tc else None
        inventory = list(tc.inventory) if tc else []
        paused = set(getattr(self.app.settings, "paused_campaigns", set()) or set())
        items = list(channels.values())
        items.sort(key=lambda ch: (
            watching is None or ch.id != watching.id, not ch.online, -(ch.viewers or 0)
        ))
        online = sum(1 for ch in items if ch.online)
        header = MDBoxLayout(orientation='vertical', adaptive_height=True, padding=(dp(16), dp(12)), spacing=dp(4))
        header.add_widget(wrap_label(
            f"[b]{online} online \u2022 {len(items)} tracked[/b]", markup=True, font_style="Body", role="large"
        ))
        header.add_widget(wrap_label(
            "Twitch counts watch time on one stream at a time; every drop "
            "that stream is eligible for progresses together.",
            font_style="Body", role="small", theme_text_color="Secondary",
        ))
        self.list_view.add_widget(header)
        for channel in items:
            is_watching = watching is not None and channel.id == watching.id
            # campaigns (and their next drop) this channel's watch time would progress
            drops = []
            for campaign in inventory:
                if campaign.id in paused:
                    continue
                try:
                    if not campaign.can_earn(channel):
                        continue
                except Exception:
                    continue
                drop = campaign.first_drop
                drops.append(drop_rewards(drop) if drop else campaign.name)
            item = MDListItem()
            icon = "play-circle" if is_watching else ("circle-medium" if channel.online else "circle-off-outline")
            item.add_widget(MDListItemLeadingIcon(icon=icon))
            name = channel.display_name + ("  \u2022  WATCHING" if is_watching else "")
            item.add_widget(MDListItemHeadlineText(text=name))
            item.add_widget(MDListItemSupportingText(text=channel.status_text))
            if drops:
                label = f"{len(drops)} drops: " if len(drops) > 1 else "Drop: "
                item.add_widget(MDListItemTertiaryText(text=label + ", ".join(drops)))
            self.list_view.add_widget(item)


class _CopyableLabel(ButtonBehavior, MDLabel):
    """Log line: a tap copies its text to the clipboard."""

    def on_release(self):
        from kivy.core.clipboard import Clipboard
        from kivy.app import App
        Clipboard.copy(self.text)
        App.get_running_app().on_notify("Logs", "Log line copied to the clipboard")


class LogsScreen(BaseScreen):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        toolbar = MDTopAppBar()
        toolbar.add_widget(MDTopAppBarTitle(text="Logs"))
        leading = MDTopAppBarLeadingButtonContainer()
        back_btn = MDActionTopAppBarButton(icon="arrow-left")
        back_btn.bind(on_release=lambda x: setattr(self.manager, 'current', 'app'))
        leading.add_widget(back_btn)
        toolbar.add_widget(leading)
        trailing = MDTopAppBarTrailingButtonContainer()
        copy_btn = MDActionTopAppBarButton(icon="content-copy")
        copy_btn.bind(on_release=self.copy_logs)
        trailing.add_widget(copy_btn)
        clear_btn = MDActionTopAppBarButton(icon="delete")
        clear_btn.bind(on_release=self.clear_logs)
        trailing.add_widget(clear_btn)
        toolbar.add_widget(trailing)
        self.layout.add_widget(toolbar)
        scroll = ScrollView()
        self.scroll_view = scroll  # Android-specific: stored for auto-scroll in add_log/on_enter
        self.list_view = MDList()
        scroll.add_widget(self.list_view)
        self.layout.add_widget(scroll)

    # Keep the widget count bounded: the miner runs for days and every message used
    # to add a widget forever (growing memory use and slower layouts).
    MAX_VISIBLE_LOGS = 300

    def _make_log_label(self, message: str) -> MDLabel:
        """Multi-line label (errors and tracebacks wrap); tap it to copy the message."""
        label = _CopyableLabel(
            text=message,
            adaptive_height=True,
            font_style="Body",
            role="small",
            padding=(dp(12), dp(4)),
        )
        label.bind(width=lambda inst, width: setattr(inst, "text_size", (width, None)))
        return label

    def _trim(self) -> None:
        extra = len(self.list_view.children) - self.MAX_VISIBLE_LOGS
        if extra > 0:
            # children[-1] is the oldest widget in Kivy
            for widget in list(self.list_view.children[-extra:]):
                self.list_view.remove_widget(widget)

    _dirty = False

    def on_enter(self, *args):
        # rebuild from the buffer: messages that arrived while hidden weren't rendered
        logger.debug("LogsScreen.on_enter: %d buffered messages", len(self.app.logs))
        if self._dirty or not self.list_view.children:
            self._dirty = False
            self.list_view.clear_widgets()
            for msg in list(self.app.logs)[-self.MAX_VISIBLE_LOGS:]:
                self.list_view.add_widget(self._make_log_label(msg))
            if self.list_view.children:
                # children[0] is the last-added widget in Kivy — scroll to newest entry
                Clock.schedule_once(
                    lambda dt: self.scroll_view.scroll_to(self.list_view.children[0])
                )

    def add_log(self, message):
        if self.manager is not None and self.manager.current != self.name:
            self._dirty = True  # rendered from app.logs on the next on_enter
            return
        item = self._make_log_label(message)
        self.list_view.add_widget(item)
        self._trim()
        # Android-specific: scroll to newest entry after layout pass
        Clock.schedule_once(lambda dt, i=item: self.scroll_view.scroll_to(i) if i.parent else None)

    def copy_logs(self, *args):
        """Copy every buffered message to the clipboard, so full errors can be shared."""
        from kivy.core.clipboard import Clipboard
        text = "\n".join(self.app.logs)
        Clipboard.copy(text)
        self.app.on_notify("Logs", f"{len(self.app.logs)} lines copied to the clipboard")

    def clear_logs(self, *args):
        self.list_view.clear_widgets()
        self.app.logs.clear()


class AppScreen(Screen):
    """Post-login full-screen shell with MDNavigationBar bottom navigation (Phase 1).

    Structure (follows KivyMD 2.x declarative-Python example exactly):
        MDBoxLayout (vertical)
        ├── MDScreenManager  — hosts MainTabScreen, InventoryTabScreen,
        │                       SettingsTabScreen, HelpTabScreen
        └── MDNavigationBar  — 4 items; MDNavigationBar KV sets size_hint_y=None
                               and height=80dp automatically

    update_*() methods delegate to the appropriate tab screen so that
    main.py callbacks can route here without knowing the tab structure.
    """

    @property
    def app(self):
        from kivy.app import App
        return App.get_running_app()

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        # MDBoxLayout mirrors the KivyMD official example: screen manager
        # expands (size_hint_y=1) and nav bar self-sizes (size_hint_y=None via KV).
        outer = MDBoxLayout(orientation='vertical')
        self.add_widget(outer)

        self.tab_manager = MDScreenManager()
        self.main_tab = MainTabScreen(name='main')
        self.inventory_tab = InventoryTabScreen(name='inventory')
        self.settings_tab = SettingsTabScreen(name='settings')
        self.help_tab = HelpTabScreen(name='help')
        for tab in (self.main_tab, self.inventory_tab, self.settings_tab, self.help_tab):
            self.tab_manager.add_widget(tab)
        outer.add_widget(self.tab_manager)

        # MDNavigationBar.__init__ does not accept positional children (Kivy Widget API);
        # items must be added via add_widget() after construction.
        nav_bar = MDNavigationBar(on_switch_tabs=self._on_switch_tabs)
        for _item in (
            _NavItem(icon='home', text='Main', active=True),
            _NavItem(icon='gift-outline', text='Inventory'),
            _NavItem(icon='cog', text='Settings'),
            _NavItem(icon='help-circle', text='Help'),
        ):
            nav_bar.add_widget(_item)
        outer.add_widget(nav_bar)

    def _on_switch_tabs(self, bar, item, item_icon, item_text):
        """Switch inner tab manager when the user taps a navigation bar item."""
        logger.debug("_on_switch_tabs: %r", item_text)
        self.tab_manager.current = item_text.lower()

    # --- Callback delegation (called by main.py) ---

    def update_status(self, status: str):
        self.main_tab.update_status(status)

    def update_channel(self, channel_name: str):
        self.main_tab.update_channel(channel_name)

    def update_drop(self, drop):
        self.main_tab.update_drop(drop)

    def update_drops(self, drops):
        self.main_tab.update_drops(drops)

    def update_progress(self, current: int, total: int):
        self.main_tab.update_progress(current, total)

    def update_inventory(self, inventory):
        self.inventory_tab.update_inventory(inventory)
