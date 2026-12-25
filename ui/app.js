"use strict";
// Screens. `S` holds the latest engine snapshots, `ui` what only the screen knows.
// Every change ends in render(), which patches the page in place.

const S = window.S = { app: {}, settings: null, twitch: null, campaigns: [], channels: [], steam: null, library: [], dst: null, stores: null, storeLibrary: [], update: {}, history: null, log: [] };
const ui = { page: "home", twitch: "now", steam: "cards", filters: new Set(["active"]), query: "", open: null, shown: 30, ach: null, picked: new Set(), sheet: null, sheetQuery: "", account: "", stores: "free", library: "" };

const PAGES = { home: "home", twitch: "twitch", steam: "steam", stores: "stores", games: "games", settings: "gear" };
const TITLES = { twitch: "Twitch", steam: "Steam" }; // the rest is translated
// Shops that give games away (core: stores/Shop.kt) and games with a page of their own: a new one goes here.
const SHOPS = { epic: "Epic Games", gog: "GOG" };
const GAMES = { dst: "Don't Starve Together" };
const COLORS = { twitch: "twitch", steam: "steam", stores: "stores", games: "dst", dst: "dst", ...Object.fromEntries(Object.keys(SHOPS).map(id => [id, "stores"])) };
const color = page => COLORS[page] ? raw(`style="--c:var(--${COLORS[page]})"`) : "";
/** A service's icon in its square: the drawing in its colour, or a store's logo on grey. */
const storeBadge = id => html`<span class="shop">${logo(id)}</span>`;
const badge = id => SHOPS[id] ? storeBadge(id) : html`<span class="svc" ${color(id)}>${icon(id)}</span>`;

// ---------------------------------------------------------------- pieces

const pageHead = (title, right = "") => html`<header class="row head"><h1 class="grow clip">${title}</h1>${right}</header>`;
const toggle = (checked, act, label, arg = "") => html`<span class="switch"><input type="checkbox" role="switch" aria-label="${label}" data-change="${act}" data-arg="${arg}" ${raw(checked ? "checked" : "")}><i></i></span>`;
const seg = (act, value, options) => html`<div class="seg" role="group">${options.map(([v, label]) => html`<button data-act="${act}" data-arg="${v}" class="${v === value ? "on" : ""}" aria-pressed="${v === value}">${label}</button>`)}</div>`;
const bar = (p, cls = "") => html`<div class="bar ${cls}"><i style="width:${Math.round(p * 1000) / 10}%"></i></div>`;
const img = (src, cls) => src ? html`<span class="frame ${cls}"><img class="${cls}" src="${src}" alt="" loading="lazy" decoding="async"></span>` : html`<span class="frame ${cls}"></span>`;
const setting = (label, hint, control) => html`<div class="row"><div class="grow"><div>${label}</div>${hint && html`<div class="muted small">${hint}</div>`}</div>${control}</div>`;
const empty = (name, text, action = "") => html`<div class="card empty">${icon(name)}<div>${text}</div>${action}</div>`;
const status = (prefix, s) => t(prefix + s.code, s.arg);

// ---------------------------------------------------------------- home

/** One service: what it is doing (with a switch) and, while it runs, the thing being farmed. */
function serviceCard(id, name, line, control, now, page = id) {
  return html`<section class="card stack ${now ? "now" : ""}" ${color(id)} data-key="${id}">
    <div class="row"><button class="row grow" data-act="go" data-arg="${page}">${badge(id)}
      <span class="grow"><h2>${name}</h2><span class="muted small clip2">${line}</span></span></button>${control}</div>${now}</section>`;
}
function homePage() {
  const { twitch, steam, dst, history: h, settings: s } = S;
  const drop = twitch.running && twitch.drops[0], p = steam.playing, app = p.apps[0];
  const steamLine = steam.blockedBy ? t("blocked", steam.blockedBy) : p.kind !== "none" ? html`${t("k_" + p.kind)} · ${since(p.since)}` : status("s_", steam.status);
  const busy = twitch.running || p.kind !== "none" || dst.running;
  return html`${pageHead("GameNap")}${networkNote()}
    ${!busy && html`<div class="muted">${t("nothing_hint")}</div>`}
    <div class="services stack">
      ${serviceCard("twitch", "Twitch", twitch.loggedIn ? status("t_", twitch.status) : t("s_signed_out"),
    twitch.loggedIn ? toggle(s.twitch.enabled, "twitchOn", "Twitch") : html`<button class="btn slim" data-act="twitchLogin">${t("sign_in")}</button>`,
    drop && html`<div class="row">${img(drop.rewards[0] ? drop.rewards[0].image : drop.gameImage, "thumb")}<div class="grow"><b class="clip">${drop.rewards.map(r => r.name).join(", ") || drop.name}</b><div class="muted small clip num">${drop.game} · ${t("remaining", fmt.minutes(drop.required - drop.minutes))}</div></div></div>${bar(drop.progress)}`)}
      ${serviceCard("steam", "Steam", steamLine,
    steam.loggedIn ? toggle(s.steam.cards || s.steam.hours, "steamOn", "Steam") : html`<button class="btn slim" data-act="go" data-arg="steam">${t("sign_in")}</button>`,
    p.kind !== "none" && html`<div class="row">${app && img(app.image, "cover")}<div class="grow"><b class="clip">${app ? app.name : p.custom}</b><div class="muted small clip num">${p.kind === "cards" ? t("cards_left", steam.cards.total) : t("games_running", p.apps.length + (p.custom ? 1 : 0))}</div></div></div>`)}
      ${serviceCard("dst", "Don't Starve Together", dst.running ? status("d_", dst.status) : t("d_stopped"), toggle(s.dst.enabled, "dstOn", "Don't Starve Together"),
    dst.running && html`${bar(dst.timed / dst.limit)}<div class="row small muted num"><span class="grow">${t("week")}: ${dst.timed}/${dst.limit}</span><span>${t("resets")} ${until(dst.resetAt)}</span></div>`, "games")}
      ${S.stores.shops.some(s => s.loggedIn) ? S.stores.shops.filter(s => s.loggedIn).map(shopCard)
    : serviceCard("stores", t("free_games_title"), t("shop_pitch"), html`<button class="btn slim" data-act="go" data-arg="stores">${t("sign_in")}</button>`)}
    </div>
    <section class="card stats num">
      ${[[h.drops, "drops"], [h.cards, "cards"], [fmt.hours(h.seconds / 3600), "hours"], [h.gifts, "gifts"], [h.games, "free_games"], [h.achievements, "achievements"]].map(([n, k]) => html`<div><b>${n}</b><span class="muted small">${t(k)}</span></div>`)}
    </section>
    <section class="stack"><h2>${t("activity")}</h2>
      ${h.events.length ? html`<div class="card flush list">${h.events.slice(0, 15).map(e => html`<div class="row">${e.image ? img(e.image, "thumb") : badge(e.service)}<div class="grow"><b class="clip2">${e.title}</b><div class="muted small clip">${t("kind_" + e.kind)}${e.detail && ` · ${e.detail}`}</div></div><span class="muted small">${fmt.ago(e.time)}</span></div>`)}</div>`
    : empty("trophy", t("no_activity"))}</section>`;
}
function shopCard(shop) {
  const waiting = shop.offers.filter(o => needsYou(o)), claiming = shop.offers.find(o => o.state === "claiming");
  return serviceCard(shop.id, SHOPS[shop.id], claiming ? t("o_claiming") : shopLine(shop),
    toggle(shop.auto, "autoClaim", t("auto_claim"), shop.id),
    waiting.length > 0 && html`<div class="row">${img(waiting[0].image, "cover")}<div class="grow"><b class="clip2">${waiting[0].title}</b><div class="muted small">${t("ends", fmt.date(waiting[0].end))}</div></div><button class="btn primary slim" data-act="claim" data-arg="${shop.id}|${waiting[0].id}">${t("claim")}</button></div>`, "stores");
}
const networkNote = () => S.app.blockedByNetwork && html`<div class="card note">${icon("alert", "sm")}<div>${t("network_blocked")}</div></div>`;

// ---------------------------------------------------------------- twitch

function twitchPage() {
  const tw = S.twitch;
  if (!tw.loggedIn) return html`${pageHead("Twitch")}<section class="card empty now">${raw(`<span class="svc">${icon("twitch")}</span>`)}<div>${t("twitch_pitch")}</div><button class="btn primary wide" data-act="twitchLogin">${t("login_twitch")}</button></section>`;
  const view = { now: twitchNow, campaigns: twitchCampaigns, channels: twitchChannels }[ui.twitch]();
  return html`${pageHead("Twitch", toggle(S.settings.twitch.enabled, "twitchOn", "Twitch"))}${networkNote()}
    ${seg("twitchTab", ui.twitch, [["now", t("tab_now")], ["campaigns", t("tab_campaigns")], ["channels", t("tab_channels")]])}${view}`;
}
function twitchNow() {
  const tw = S.twitch, c = tw.channel;
  return html`<section class="card now stack">
      <div class="row"><span class="svc">${icon("twitch")}</span><div class="grow"><h2 class="clip">${status("t_", tw.status)}</h2><div class="muted small clip">${c ? `${c.game || ""} · ${t("viewers", fmt.number(c.viewers))}` : tw.user}</div></div>
      ${c && html`<button class="icon-btn" data-act="open" data-arg="https://www.twitch.tv/${c.login}" aria-label="Twitch">${icon("link")}</button>`}</div>
      ${c && c.title && html`<div class="muted small clip2">${c.title}</div>`}
      ${tw.running && !c && ["idle", "no_channels"].includes(tw.status.code) && html`<div class="muted small">${t("idle_hint")}</div>`}
    </section>
    ${tw.drops.length > 0 && html`<section class="card flush list">${tw.drops.map(d => html`<div class="stack" data-key="${d.id}"><div class="row">${img(d.rewards[0] ? d.rewards[0].image : d.gameImage, "thumb")}<div class="grow"><b class="clip2">${d.rewards.map(r => r.name).join(", ") || d.name}</b><div class="muted small clip">${d.game} · ${d.campaign}</div></div></div>
      ${bar(d.progress)}<div class="row small muted num"><span class="grow">${d.minutes}/${d.required} min</span><span>${t("remaining", fmt.minutes(d.required - d.minutes))}</span></div></div>`)}</section>`}
    ${tw.drops.length > 1 && html`<div class="note">${icon("check", "sm")}<div>${t("many_drops", tw.drops.length)}</div></div>`}
    ${tw.queue.length > 1 && html`<section class="stack"><h2>${t("next_games")}</h2><div class="chips">${tw.queue.slice(0, 12).map(g => html`<span class="chip"><span class="clip">${g}</span></span>`)}</div></section>`}`;
}
function campaignList() {
  const q = ui.query.toLowerCase(), f = ui.filters;
  const states = ["active", "upcoming", "done"].filter(x => f.has(x));
  return S.campaigns.filter(c => (!f.has("linked") || c.linked) && (!states.length || states.includes(c.state)) && (!q || (c.game + " " + c.name).toLowerCase().includes(q)));
}
function campaignCard(c) {
  const s = S.settings.twitch, open = ui.open === c.id;
  const tag = c.paused ? ["paused", ""] : c.earning ? ["earning", "good"] : [c.state, c.state === "done" ? "gold" : ""];
  return html`<article class="card stack" data-key="${c.id}"><div class="row top">
      <button class="row top grow" data-act="openCampaign" data-arg="${c.id}" aria-expanded="${open}">${img(c.image, "art")}<span class="grow stack tight"><b class="clip2">${c.game}</b><span class="muted small clip2">${c.name}</span>
        <span class="chips"><span class="tag ${tag[1]}">${t("c_" + tag[0])}</span>${!c.linked && html`<span class="tag bad">${t("not_linked")}</span>`}${c.badge && html`<span class="tag">${t("badge")}</span>`}</span></span></button>
      ${c.state !== "done" && html`<button class="icon-btn ${c.paused ? "on" : ""}" data-act="pauseCampaign" data-arg="${c.id}" aria-label="${c.paused ? t("resume") : t("pause")}">${icon(c.paused ? "play" : "pause")}</button>`}</div>
    ${bar(c.progress, c.state === "done" ? "done" : "")}
    <div class="row small muted num"><span class="grow">${c.claimed}/${c.drops.length} drops</span><span>${c.state === "upcoming" ? t("starts", fmt.date(c.startsAt)) : t("ends", fmt.date(c.endsAt))}</span></div>
    ${open && html`<div class="list">${c.drops.map(d => html`<div class="row">${img(d.rewards[0] && d.rewards[0].image, "thumb")}<div class="grow"><div class="clip2">${d.rewards.map(r => r.name).join(", ") || d.name}</div><div class="muted small num">${d.claimed ? t("c_done") : `${d.minutes}/${d.required} min`}</div></div><span class="tick ${d.claimed ? "on" : ""}">${icon("check", "sm")}</span></div>`)}</div>
      <div class="muted small">${c.channelCount ? t("only_channels", c.channels.join(", ") + (c.channelCount > c.channels.length ? ` +${c.channelCount - c.channels.length}` : "")) : t("any_channel")}</div>
      <div class="chips"><button class="btn slim" data-act="priority" data-arg="${c.game}">${icon("star", "sm" + (s.priority.includes(c.game) ? " fill gold" : ""))}${t(s.priority.includes(c.game) ? "prioritized" : "prioritize")}</button>
        <button class="btn slim" data-act="exclude" data-arg="${c.game}">${icon("close", "sm")}${t(s.exclude.includes(c.game) ? "excluded" : "exclude_game")}</button>
        ${!c.linked && c.linkUrl && html`<button class="btn slim" data-act="open" data-arg="${c.linkUrl}">${icon("link", "sm")}${t("link_account")}</button>`}</div>`}
  </article>`;
}
function twitchCampaigns() {
  if (!S.campaigns.length) return empty(S.twitch.running ? "refresh" : "twitch", S.twitch.running ? t("loading") : t("start_to_see"));
  const list = campaignList();
  return html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search_campaign")}" value="${ui.query}" data-input="query" data-keep></div>
    <div class="chips">${["linked", "active", "upcoming", "done"].map(f => html`<button class="chip ${ui.filters.has(f) ? "on" : ""}" aria-pressed="${ui.filters.has(f)}" data-act="filter" data-arg="${f}">${t("f_" + f)}</button>`)}</div>
    ${list.length ? list.slice(0, ui.shown).map(campaignCard) : empty("search", t("no_match"))}
    ${list.length > ui.shown && html`<button class="btn wide" data-act="more">${t("show_more", Math.min(30, list.length - ui.shown))}</button>`}`;
}
function twitchChannels() {
  if (!S.channels.length) return empty("eye", t("no_channels_yet"));
  return html`<section class="card flush list">${S.channels.slice(0, 60).map(c => html`<div class="row ${c.online ? "" : "dim"}" data-key="ch${c.id}"><div class="grow"><b class="clip">${c.name}</b><div class="muted small clip">${c.online ? `${c.game || ""} · ${t("viewers", fmt.number(c.viewers))}` : t("offline")}</div></div>${c.watching && html`<span class="tag good">${t("c_earning")}</span>`}<button class="icon-btn" data-act="open" data-arg="https://www.twitch.tv/${c.login}" aria-label="${c.name}">${icon("link", "sm")}</button></div>`)}</section>`;
}

// ---------------------------------------------------------------- steam

function steamPage() {
  const st = S.steam;
  if (!st.loggedIn) return html`${pageHead("Steam")}${steamLogin()}`;
  if (ui.ach) return achievementsPage();
  const view = { cards: steamCards, hours: steamHours, achievements: steamAchievements }[ui.steam]();
  return html`<header class="row head">${img(st.user.avatar, "face")}<div class="grow"><h1 class="clip" style="font-size:20px">${st.user.name || "Steam"}</h1><div class="small ${st.online ? "good" : "muted"}">${status("s_", st.status)}</div></div></header>
    ${networkNote()}${steamPlaying()}
    ${seg("steamTab", ui.steam, [["cards", t("tab_cards")], ["hours", t("tab_hours")], ["achievements", t("tab_achievements")]])}${view}`;
}
function steamPlaying() {
  const st = S.steam, p = st.playing;
  if (st.blockedBy) return html`<div class="card note">${icon("pause", "sm")}<div>${t("blocked", st.blockedBy)}</div></div>`;
  if (p.kind === "none") return "";
  const names = [p.custom, ...p.apps.map(a => a.name)].filter(Boolean);
  return html`<section class="card now stack"><div class="row">${p.apps[0] && img(p.apps[0].image, "cover")}<div class="grow"><div class="muted small">${t("k_" + p.kind)}</div><h2 class="clip2">${names[0]}${names.length > 1 && ` +${names.length - 1}`}</h2></div></div>
    <div class="big num">${since(p.since)}</div>
    ${p.kind === "warmup" ? html`<div class="muted small">${t("warmup_hint")}</div>` : p.kind === "cards" && html`<div class="muted small">${t("next_check")} ${until(st.cards.nextCheck)}</div>`}</section>`;
}
function steamLogin() {
  const st = S.steam, cancel = html`<button class="btn wide" data-act="call" data-arg="steam.cancel">${t("cancel")}</button>`;
  if (st.guard) return html`<section class="card now stack"><h2>Steam Guard</h2>
    <div>${st.guard.type === "email" ? t("guard_email", st.guard.email) : t("guard_" + st.guard.type)}</div>${st.guard.wrong && html`<div class="bad small">${t("wrong_code")}</div>`}
    ${st.guard.type === "confirm" ? html`<button class="btn primary wide" data-act="openSteam">${icon("link", "sm")}${t("open_steam")}</button>${st.guard.canType && html`<button class="btn wide" data-act="call" data-arg="steam.useCode">${t("use_code")}</button>`}`
      : html`<form class="stack" data-submit="guard"><input class="field num" name="code" autocomplete="one-time-code" autocapitalize="characters" maxlength="5" placeholder="${t("code")}" aria-label="${t("code")}" data-keep><button class="btn primary wide">${t("sign_in")}</button></form>`}
    ${cancel}</section>`;
  if (st.qr) {
    const [size, path] = st.qr.path.split(/ (.*)/s);
    return html`<section class="card now stack"><h2>${t("scan_qr")}</h2><div class="muted small">${t("scan_hint")}</div>
      <div class="qr"><svg viewBox="0 0 ${size} ${size}" shape-rendering="crispEdges" role="img" aria-label="QR"><path d="${path}" fill="#000"/></svg></div>${cancel}</section>`;
  }
  if (["connecting", "qr_wait", "password_wait", "logging_in", "reconnecting"].includes(st.status.code))
    return html`<section class="card now empty">${icon("refresh")}<div>${status("s_", st.status)}</div>${cancel}</section>`;
  return html`<section class="card now stack"><div class="row"><span class="svc">${icon("steam")}</span><div class="grow">${t("steam_pitch")}</div></div>
      ${st.status.code === "error" && html`<div class="bad" role="alert">${t("e_" + st.status.arg)}</div>`}
      <form class="stack" data-submit="password"><input class="field" name="account" autocomplete="username" autocapitalize="none" value="${ui.account || ""}" placeholder="${t("account")}" aria-label="${t("account")}" data-keep><input class="field" name="password" type="password" autocomplete="current-password" placeholder="${t("password")}" aria-label="${t("password")}" data-keep>
        <div class="muted small">${t("password_note")}</div><button class="btn primary wide">${t("sign_in")}</button></form></section>
    <section class="card stack"><button class="btn wide" data-act="call" data-arg="steam.qr">${t("login_qr")}</button><div class="muted small">${t("login_qr_hint")}</div></section>`;
}
function steamCards() {
  const c = S.steam.cards, s = S.settings.steam;
  return html`<section class="card stack"><div class="row"><div class="grow"><h2>${c.scanned ? t("cards_left", c.total) : t("farm_cards")}</h2><div class="muted small">${c.scanned ? t("in_games", c.games.length) : s.cards ? t("loading") : t("cards_off_hint")}</div></div>${toggle(s.cards, "steamCards", t("farm_cards"))}</div>
      ${c.error && html`<div class="bad small">${c.error}</div>`}
      <div class="stack tight">${seg("strategy", s.strategy, [["smart", t("st_smart")], ["solo", t("st_solo")]])}<div class="muted small">${t("st_" + s.strategy + "_hint")}</div></div></section>
    ${c.games.length > 0 ? html`<section class="card flush list">${c.games.slice(0, 100).map(g => html`<div class="row ${g.skip ? "dim" : ""}" data-key="card${g.id}">${img(g.image, "cover")}<div class="grow"><div class="clip2">${g.name}</div><div class="muted small num">${g.cards === 1 ? t("card_1") : t("card_n", g.cards)} · ${fmt.hours(g.hours)} h</div></div>${g.active ? html`<span class="tag good">${t("c_earning")}</span>` : html`<button class="btn slim" data-act="skip" data-arg="${g.id}">${t(g.skip ? "unskip" : "skip")}</button>`}</div>`)}</section>`
    : c.scanned && empty("cards", t("no_cards"))}
    ${s.cards && html`<button class="btn wide" data-act="call" data-arg="steam.rescan">${icon("refresh", "sm")}${t("rescan")}</button>`}`;
}
function steamHours() {
  const st = S.steam, s = S.settings.steam, day = new Date().toLocaleDateString("sv"), h = S.history;
  return html`<section class="card stack"><div class="row"><div class="grow"><h2>${t("farm_hours")}</h2><div class="muted small">${t("hours_hint")}</div></div>${toggle(s.hours, "steamHours", t("farm_hours"))}</div>
      ${st.hours.length > 0 && html`<div class="list">${st.hours.map(g => html`<div class="row" data-key="h${g.id}">${img(g.image, "cover")}<div class="grow clip2">${g.name}</div><button class="icon-btn" data-act="hoursGame" data-arg="${g.id}" aria-label="${t("skip")} ${g.name}">${icon("close", "sm")}</button></div>`)}</div>`}
      <button class="btn wide" data-act="sheet" data-arg="hours">${icon("plus", "sm")}${t("choose_games")} (${st.hours.length}/32)</button></section>
    <section class="card stats num" style="grid-template-columns:repeat(3,1fr)">${[[fmt.minutes(st.session.seconds / 60), "session"], [fmt.minutes((h.secondsByDay[day] || 0) / 60), "today"], [fmt.hours(h.seconds / 3600) + " h", "total"]].map(([v, k]) => html`<div><b style="font-size:17px">${v}</b><span class="muted small">${t(k)}</span></div>`)}</section>
    <section class="card stack"><div><h2>${t("custom_name")}</h2><div class="muted small">${t("custom_hint")}</div></div><input class="field" maxlength="60" placeholder="${t("custom_ph")}" aria-label="${t("custom_name")}" value="${s.customName}" data-change="customName">
      ${setting(t("sleep"), s.sleepUntil > Date.now() && html`${t("sleep_in")} ${until(s.sleepUntil)}`, "")}
      <div class="chips" style="margin-top:-6px">${[[0, t("sleep_off")], ...[1, 2, 4, 8, 12].map(n => [n, n + " h"])].map(([v, l]) => { const on = s.sleepUntil ? v === ui.sleep : v === 0; return html`<button class="chip ${on ? "on" : ""}" aria-pressed="${on}" data-act="sleep" data-arg="${v}">${l}</button>`; })}</div>
      <div class="stack tight"><div>${t("persona")}</div>${seg("persona", s.persona, [["invisible", t("p_invisible")], ["online", t("p_online")], ["offline", t("p_offline")]])}</div></section>`;
}
function gameRows(act, query, chosen) {
  const q = query.toLowerCase();
  const list = S.library.filter(g => !q || g.name.toLowerCase().includes(q));
  if (chosen) list.sort((a, b) => chosen.includes(b.id) - chosen.includes(a.id));
  return html`<div class="list">${list.slice(0, 80).map(g => html`<button class="row ${chosen && chosen.includes(g.id) ? "on" : ""}" style="width:100%" data-key="g${g.id}" data-act="${act}" data-arg="${g.id}">${img(g.image, "cover")}<span class="grow"><span class="clip2">${g.name}</span><span class="muted small num">${fmt.hours(g.minutes / 60)} h</span></span>${chosen ? html`<span class="tick">${icon("check", "sm")}</span>` : icon("chevron", "sm")}</button>`)}</div>`;
}
function queueCard() {
  const q = S.steam.queue, s = S.settings.steam;
  if (!q.length) return "";
  return html`<section class="card stack"><div class="row"><div class="grow"><h2>${t("queue")} (${q.length})</h2><div class="muted small">${t("queue_next")} ${until(S.steam.nextUnlock)}</div></div></div>
    <div class="list">${q.slice(0, 4).map(a => html`<div class="row">${img(a.icon, "thumb")}<div class="grow"><div class="clip">${a.name}</div><div class="muted small clip">${a.game}</div></div></div>`)}</div>
    <div class="stack tight"><div class="muted small">${t("between")}</div>${seg("interval", `${s.queueMin}-${s.queueMax}`, ["1-3", "3-12", "15-45", "60-180"].map(v => [v, t("min_range", v.replace("-", "–"))]))}</div>
    <button class="btn wide danger" data-act="call" data-arg="steam.clearQueue">${t("queue_clear")}</button></section>`;
}
function steamAchievements() {
  if (!S.library.length) return html`${queueCard()}${empty("trophy", t("library_empty"))}`;
  return html`${queueCard()}<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search_game")}" value="${ui.query}" data-input="query" data-keep></div><section class="card flush">${gameRows("achievements", ui.query)}</section>`;
}
function achievementsPage() {
  const a = ui.ach, back = html`<button class="icon-btn" data-act="closeAch" aria-label="${t("tab_achievements")}">${icon("back")}</button>`;
  const head = html`<header class="row head">${back}<h1 class="grow clip" style="font-size:20px">${a.name}</h1></header>`;
  if (a.error) return html`${head}${empty("trophy", a.error)}`;
  if (!a.achievements) return html`${head}${empty("refresh", t("loading"))}`;
  if (!a.achievements.length) return html`${head}${empty("trophy", t("ach_none"))}`;
  const unlocked = a.achievements.filter(x => x.unlocked).length, n = ui.picked.size;
  const locking = n > 0 && a.achievements.filter(x => ui.picked.has(x.id)).every(x => x.unlocked);
  return html`${head}<section class="card stack"><div class="row"><b class="grow num">${t("ach_progress", `${unlocked}/${a.achievements.length}`)}</b><button class="btn slim" data-act="pickAll">${t(n ? "unselect" : "select_all")}</button></div>${bar(unlocked / a.achievements.length, unlocked === a.achievements.length ? "done" : "")}</section>
    <section class="card flush list">${a.achievements.map(x => html`<button class="row ${ui.picked.has(x.id) ? "on" : ""} " style="width:100%" data-key="a${x.id}" data-act="pick" data-arg="${x.id}" aria-pressed="${ui.picked.has(x.id)}" ${raw(x.protected ? "disabled" : "")}>${img(x.icon, "thumb")}
      <span class="grow"><b class="clip2 ${x.unlocked ? "gold" : ""}">${x.name}</b><span class="muted small clip2">${x.description || (x.hidden ? t("hidden_ach") : "")}</span><span class="muted small num">${x.protected ? t("protected") : [x.time ? fmt.date(x.time) : "", x.rarity != null ? t("rarity", x.rarity.toLocaleString(lang(), { maximumFractionDigits: 1 }) + "%") : ""].filter(Boolean).join(" · ")}</span></span>${x.protected ? icon("lock", "sm") : html`<span class="tick">${icon("check", "sm")}</span>`}</button>`)}</section>
    ${n > 0 && html`<div class="bulk stack"><div class="small muted">${t("selected", n)}</div><div class="pair"><button class="btn primary" data-act="applyAch" data-arg="${locking ? "" : "1"}">${t(locking ? "lock_now" : "unlock_now")}</button><button class="btn" style="background:var(--surface)" data-act="queueAch" ${raw(locking ? "disabled" : "")}>${t("queue_it")}</button></div></div>`}`;
}

// ---------------------------------------------------------------- stores

const isFree = o => !["upcoming", "claimed", "owned"].includes(o.state);
/** Free now and the app can't (or may not) finish it alone. */
const needsYou = o => ["free", "needs_user", "signed_out", "failed"].includes(o.state);
function shopLine(shop) {
  if (!shop.loggedIn) return t("s_signed_out");
  if (shop.problem) return t("shop_" + shop.problem);
  if (!shop.checkedAt) return t("loading");
  const now = shop.offers.filter(o => o.state !== "upcoming"), open = now.filter(isFree).length;
  return !now.length ? t("nothing_free") : open ? t(open === 1 ? "free_1" : "free_n", open) : t("all_claimed");
}
function storesPage() {
  const shops = S.stores.shops, mine = shops.filter(s => s.loggedIn), owner = mine.length > 0 || S.steam.loggedIn, library = ui.stores === "library" && owner;
  const logins = shops.filter(s => !s.loggedIn).map(shopLogin);
  return html`${pageHead(t("stores"), html`<button class="icon-btn" data-act="call" data-arg="stores.refresh" aria-label="${t("check_now")}">${icon("refresh")}</button>`)}${networkNote()}
    ${owner && seg("storesTab", ui.stores, [["free", t("tab_free")], ["library", t("tab_library")]])}
    ${!mine.length && !library && html`<div class="muted">${t("shop_pitch")}</div>${logins}`}
    ${library ? storeLibrary() : html`${mine.length > 0 && autoClaimCard(mine)}${freeGames(shops)}`}
    ${mine.length > 0 && !library && logins}`;
}
function shopLogin(shop) {
  return html`<section class="card stack" data-key="login-${shop.id}"><div class="row">${badge(shop.id)}<div class="grow"><h2>${SHOPS[shop.id]}</h2><div class="${shop.problem === "signed_out" ? "bad" : "muted"} small">${t(shop.problem === "signed_out" ? "shop_signed_out" : "shop_what_" + shop.id)}</div></div>
      <button class="btn primary slim" data-act="shopLogin" data-arg="${shop.id}">${t("sign_in")}</button></div></section>`;
}
function autoClaimCard(shops) {
  const line = shop => shop.busy ? t("checking") : shop.problem ? t("shop_" + shop.problem) : shop.nextCheck > Date.now() ? html`${t("next_check")} ${until(shop.nextCheck)}` : "";
  return html`<section class="card stack"><div><b>${t("auto_claim")}</b><div class="muted small">${t("auto_claim_hint")}</div></div>
    <div class="list">${shops.map(shop => html`<div class="row" data-key="auto-${shop.id}">${badge(shop.id)}<div class="grow"><b>${SHOPS[shop.id]}</b><div class="muted small">${line(shop)}</div></div>${toggle(shop.auto, "autoClaim", `${t("auto_claim")}: ${SHOPS[shop.id]}`, shop.id)}</div>`)}</div></section>`;
}
function offerTag(o) {
  const kind = { claimed: "good", owned: "good", claiming: "gold", needs_user: "gold", signed_out: "gold", unavailable: "bad", not_free: "bad" }[o.state] || "";
  return html`<span class="tag ${kind}">${t("o_" + o.state)}</span>`;
}
/** Every store's games in one list; the logo tells whose they are. */
function freeGames(shops) {
  const all = shops.flatMap(shop => shop.offers.map(o => ({ ...o, shop }))), price = o => o.price && html`<span class="old">${o.price}</span> `;
  const now = all.filter(o => o.state !== "upcoming").sort((a, b) => isFree(b) - isFree(a)), soon = all.filter(o => o.state === "upcoming").sort((a, b) => a.start - b.start);
  const waiting = shops.some(s => !s.checkedAt && !s.problem);
  return html`${now.map(o => html`<section class="card stack ${isFree(o) ? "now" : ""}" ${color(o.shop.id)} data-key="o${o.shop.id}${o.id}">${img(o.image, "poster")}
      <div class="row top">${badge(o.shop.id)}<div class="grow"><h2 class="clip2">${o.title}</h2><div class="muted small">${price(o)}${t("free")} · ${t("ends", fmt.date(o.end))}</div></div>${offerTag(o)}</div>
      ${o.state === "needs_user" && html`<div class="muted small">${t(["captcha", "terms", "age", "pin", "base_game", "security"].includes(o.detail) ? "u_" + o.detail : "u_other")}</div>`}
      ${(!o.shop.loggedIn || needsYou(o)) && html`<button class="btn ${o.shop.loggedIn ? "primary" : ""} wide" data-act="claim" data-arg="${o.shop.id}|${o.id}">${t(o.shop.loggedIn ? "claim" : "see_store")}</button>`}</section>`)}
    ${!all.length && empty("stores", t(waiting ? "loading" : shops.every(s => s.problem) ? "shop_error" : "nothing_free"))}
    ${soon.length > 0 && html`<section class="stack"><h2>${t("soon_free")}</h2><div class="card flush list">${soon.map(o => html`<div class="row" data-key="s${o.id}">${img(o.image, "cover")}<div class="grow"><b class="clip2">${o.title}</b><div class="muted small">${price(o)}${t("starts", fmt.date(o.start))}</div></div></div>`)}</div></section>`}`;
}
/** Every game of every connected store, A to Z, one group per store. Sorted again only when a list changes. */
const LIBRARIES = { ...SHOPS, steam: "Steam" };
let sorted = {};
function libraries() {
  if (sorted.shops !== S.storeLibrary || sorted.steam !== S.library) {
    const byName = new Intl.Collator(undefined, { sensitivity: "base", numeric: true }).compare, groups = {};
    for (const g of S.storeLibrary) (groups[g.shop] = groups[g.shop] || []).push(g);
    groups.steam = S.library.map(g => ({ shop: "steam", id: g.id, title: g.name, image: g.image, minutes: g.minutes, added: 0 }));
    for (const id in groups) groups[id].sort((a, b) => byName(a.title, b.title));
    sorted = { shops: S.storeLibrary, steam: S.library, groups };
  }
  const connected = id => id === "steam" ? S.steam.loggedIn : (S.stores.shops.find(s => s.id === id) || {}).loggedIn;
  return Object.keys(LIBRARIES).filter(connected).map(id => ({ id, games: sorted.groups[id] || [] }));
}
function storeLibrary() {
  const all = libraries(), only = all.some(l => l.id === ui.library) ? ui.library : "", q = ui.query.trim().toLowerCase(), total = all.reduce((n, l) => n + l.games.length, 0);
  const chip = (id, name, n) => html`<button class="chip ${id === only ? "on" : ""}" aria-pressed="${id === only}" data-act="library" data-arg="${id}">${name} <span class="num">${fmt.number(n)}</span></button>`;
  const waiting = id => id === "steam" ? !S.steam.online : S.stores.shops.some(s => s.id === id && s.busy);
  let left = ui.shown;
  const groups = all.filter(l => !only || l.id === only).map(l => ({ ...l, found: q ? l.games.filter(g => g.title.toLowerCase().includes(q)) : l.games })).filter(l => !q || l.found.length).map(l => {
    const rows = l.found.slice(0, Math.max(0, left)); left -= l.found.length;
    return html`<section data-key="lib-${l.id}"><div class="row libhead">${storeBadge(l.id)}<div class="grow"><h2>${LIBRARIES[l.id]}</h2><div class="muted small num">${l.found.length === 1 ? t("game_1") : t("game_n", fmt.number(l.found.length))}</div></div></div>
      ${l.found.length === 0 ? html`<div class="card muted">${t(waiting(l.id) ? "loading" : "store_library_empty")}</div>` : rows.length > 0 && html`<div class="card flush list">${rows.map(g => html`<div class="row" data-key="l${g.shop}${g.id}">${img(g.image, "cover")}<div class="grow"><div class="clip2">${g.title}</div><div class="muted small num clip">${[g.minutes > 0 && `${fmt.hours(g.minutes / 60)} h`, g.added > 0 && t("added", new Date(g.added).toLocaleDateString(lang()))].filter(Boolean).join(" · ")}</div></div></div>`)}</div>`}</section>`;
  });
  return html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search_n_games", fmt.number(total))}" value="${ui.query}" data-input="query" data-keep></div>
    ${all.length > 1 && html`<div class="chips line">${chip("", t("all"), total)}${all.map(l => chip(l.id, LIBRARIES[l.id].replace(" Games", ""), l.games.length))}</div>`}
    ${groups.length ? groups : empty("search", t("no_match"))}
    ${left < 0 && html`<div data-more></div>`}`;
}
/** Long lists grow while scrolling: every row is there without drawing hundreds at once. */
function growList() {
  const end = document.querySelector("[data-more]");
  if (end && end.getBoundingClientRect().top < innerHeight * 2) { ui.shown += 60; render(); }
}
document.getElementById("page").addEventListener("scroll", growList, { passive: true });

// ---------------------------------------------------------------- games

/** One page per game; the picker shows up with the second one. */
function gamesPage() {
  const ids = Object.keys(GAMES), id = ui.game || ids[0];
  return html`${ids.length > 1 && seg("game", id, ids.map(g => [g, GAMES[g]]))}${{ dst: dstPage }[id]()}`;
}

function dstPage() {
  const d = S.dst, s = S.settings.dst;
  return html`${pageHead("Don't Starve Together", toggle(s.enabled, "dstOn", "Don't Starve Together"))}${networkNote()}
    <section class="card now stack"><div class="row"><span class="svc">${icon("dst")}</span><div class="grow"><h2>${status("d_", d.status)}</h2><div class="muted small">${t("week")}: ${d.timed}/${d.limit} · ${t("resets")} ${until(d.resetAt)}</div></div></div>
      <div class="slots" role="img" aria-label="${d.timed}/${d.limit}">${Array.from({ length: d.limit }, (_, i) => html`<i class="${i < d.timed ? "on" : ""}">${icon(i < d.timed ? "check" : "dst", "sm")}</i>`)}</div>
      ${d.status.code === "retrying" && html`<div class="muted small">${d.status.arg}</div>`}
      ${!S.steam.loggedIn ? html`<button class="btn primary wide" data-act="go" data-arg="steam">${t("go_steam")}</button>`
    : !d.official && html`<div class="muted small">${t("own_count")}</div>${d.canReadKlei && html`<button class="btn wide" data-act="connectKlei">${icon("link", "sm")}${t("connect_klei")}</button>`}`}</section>
    <section class="pair num">${[["next_signal", d.status.code === "running" ? until(d.nextTick) : "–"], ["last_daily", d.lastDaily ? new Date(d.lastDaily).toLocaleDateString(lang(), { day: "2-digit", month: "short" }) : "–"], ["accrued", fmt.minutes(d.minutes)], ["items", d.items ? fmt.number(d.items) : "–"]].map(([k, v]) => html`<div class="card"><div class="muted small">${t(k)}</div><b style="font-size:20px">${v}</b></div>`)}</section>
    <section class="card">${setting(t("open_boxes"), t("open_boxes_hint"), toggle(s.autoOpen, "dstOpen", t("open_boxes")))}</section>
    ${d.gifts.length > 0 && html`<section class="stack"><h2>${t("received")}</h2><div class="card flush list">${d.gifts.map(g => html`<div class="row"><div class="grow"><b>${g.item}</b><div class="muted small">${t(g.source)}</div></div><span class="muted small">${fmt.ago(g.time)}</span></div>`)}</div></section>`}
    <div class="note">${icon("alert", "sm")}<div>${t("dst_pitch")}</div></div>`;
}

// ---------------------------------------------------------------- settings

function gameChips(key) {
  return html`<div class="chips">${S.settings.twitch[key].map((g, i) => html`<button class="chip" data-act="${key === "priority" ? "priority" : "exclude"}" data-arg="${g}">${key === "priority" && html`<b class="num">${i + 1}</b>`}<span class="clip">${g}</span>${icon("close", "sm")}</button>`)}<button class="chip" data-act="sheet" data-arg="${key}">${icon("plus", "sm")}${t("add_game")}</button></div>`;
}
function settingsPage() {
  const s = S.settings, tw = s.twitch, st = S.steam;
  const pick = (label, act, value, options) => html`<div class="stack" style="gap:8px"><div>${label}</div>${seg(act, value, options)}</div>`;
  return html`${pageHead(t("settings"))}
    ${S.app.battery === false && html`<section class="card row"><div class="grow"><b>${t("battery")}</b><div class="muted small">${t("battery_hint")}</div></div><button class="btn primary slim" data-act="battery">${t("allow")}</button></section>`}
    <section class="stack"><h2>${t("accounts")}</h2><div class="card flush list">
      <div class="row"><span class="svc" ${color("twitch")}>${icon("twitch")}</span><div class="grow"><b class="clip">${S.twitch.loggedIn ? S.twitch.user : "Twitch"}</b><div class="muted small">${S.twitch.loggedIn ? "Twitch" : t("s_signed_out")}</div></div><button class="btn slim" data-act="${S.twitch.loggedIn ? "logoutTwitch" : "twitchLogin"}">${t(S.twitch.loggedIn ? "sign_out" : "sign_in")}</button></div>
      <div class="row"><span class="svc" ${color("steam")}>${icon("steam")}</span><div class="grow"><b class="clip">${st.loggedIn ? st.user.name : "Steam"}</b><div class="muted small">${st.loggedIn ? "Steam · DST" : t("s_signed_out")}</div></div><button class="btn slim" data-act="${st.loggedIn ? "logoutSteam" : "go"}" data-arg="steam">${t(st.loggedIn ? "sign_out" : "sign_in")}</button></div>
      ${S.stores.shops.map(shop => html`<div class="row">${badge(shop.id)}<div class="grow"><b class="clip">${shop.loggedIn && shop.user || SHOPS[shop.id]}</b><div class="muted small">${shop.loggedIn ? SHOPS[shop.id] : t("s_signed_out")}</div></div><button class="btn slim" data-act="${shop.loggedIn ? "shopLogout" : "go"}" data-arg="${shop.loggedIn ? shop.id : "stores"}">${t(shop.loggedIn ? "sign_out" : "sign_in")}</button></div>`)}</div></section>
    <section class="stack"><h2>${t("general")}</h2><div class="card flush list">
      ${pick(t("language"), "language", lang(), [["en", "English"], ["pt-BR", "Português"]])}
      ${pick(t("theme"), "theme", s.theme, [["dark", t("dark")], ["light", t("light")]])}
      ${setting(t("notifications"), t("notifications_hint"), toggle(s.notifications, "set", t("notifications"), "notifications"))}
      ${setting(t("wifi"), t("wifi_hint"), toggle(s.wifiOnly, "set", t("wifi"), "wifiOnly"))}
      ${setting(t("boot"), t("boot_hint"), toggle(s.startOnBoot, "set", t("boot"), "startOnBoot"))}</div></section>
    <section class="stack"><h2>Twitch</h2><div class="card flush list">
      ${pick(t("mode"), "mode", tw.priorityMode, ["PRIORITY_ONLY", "ENDING_SOONEST", "LOW_AVAILABILITY"].map(m => [m, t(m)]))}
      <div class="stack"><div>${t("priority_games")}<div class="muted small">${t("priority_hint")}</div></div>${gameChips("priority")}</div>
      <div class="stack"><div>${t("ignored_games")}</div>${gameChips("exclude")}</div>
      ${setting(t("unlinked"), t("unlinked_hint"), toggle(tw.unlinked, "set", t("unlinked"), "twitch.unlinked"))}
      ${setting(t("badges"), "", toggle(tw.badges, "set", t("badges"), "twitch.badges"))}</div></section>
    <section class="stack"><h2>${t("about")}</h2><div class="card stack"><div class="row"><div class="grow">GameNap <span class="muted num">${S.app.version}</span></div>${S.update.supported && html`<button class="btn slim" data-act="checkUpdate">${S.update.version ? t("update_to", S.update.version) : t("check_updates")}</button>`}</div><div class="note">${icon("alert", "sm")}<div>${t("risk")}</div></div>
      <button class="btn wide" data-act="selftest">${icon("check", "sm")}${t("selftest")}</button>
      <button class="btn wide" data-act="sheet" data-arg="logs">${icon("list", "sm")}${t("logs")}</button></div></section>`;
}

// ---------------------------------------------------------------- bottom sheet

function sheetView() {
  if (ui.sheet === "logs") return html`<div role="dialog" aria-label="${t("logs")}"><div class="row"><h2 class="grow">${t("logs")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("done")}">${icon("close")}</button></div>
    <div class="scroll log">${S.log.slice(-200).reverse().map(([time, level, tag, text]) => html`<div class="${level}">${time} ${tag}: ${text}</div>`)}</div><div class="pair"><button class="btn primary" data-act="copyLog">${t("copy")}</button><button class="btn" data-act="call" data-arg="log.clear">${t("clear")}</button></div></div>`;
  if (ui.sheet === "selftest") return html`<div role="dialog" aria-label="${t("selftest")}"><div class="row"><div class="grow"><h2>${t("selftest")}</h2><div class="muted small">${t("selftest_hint")}</div></div><button class="icon-btn" data-act="sheet" aria-label="${t("done")}">${icon("close")}</button></div>
    <div class="scroll">${ui.test ? html`<div class="list">${ui.test.checks.map(c => html`<div class="row top"><span class="${c.ok ? "good" : c.ok === false ? "bad" : "muted"}">${icon(c.ok ? "check" : c.ok === false ? "close" : "pause", "sm")}</span><div class="grow"><b>${c.name}</b><div class="muted small" style="overflow-wrap:anywhere">${c.detail}</div></div></div>`)}</div>` : html`<div class="empty">${icon("refresh")}<div>${t("testing")}…</div></div>`}</div>
    <button class="btn primary wide" data-act="copyReport" ${raw(ui.test ? "" : "disabled")}>${t("copy_report")}</button></div>`;
  const search = placeholder => html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${placeholder}" value="${ui.sheetQuery}" data-input="sheetQuery" data-keep></div>`;
  if (ui.sheet === "hours") {
    const chosen = S.settings.steam.hoursApps;
    return html`<div role="dialog" aria-label="${t("choose_games")}"><div class="row"><h2 class="grow">${t("choose_games")}</h2><span class="muted num">${chosen.length}/32</span></div>${search(t("search_game"))}
      <div class="scroll">${S.library.length ? gameRows("hoursGame", ui.sheetQuery, chosen) : empty("steam", t("library_empty"))}</div><button class="btn primary wide" data-act="sheet">${t("done")}</button></div>`;
  }
  const chosen = S.settings.twitch[ui.sheet], q = ui.sheetQuery.trim().toLowerCase();
  const games = [...new Map(S.campaigns.map(c => [c.game, c])).values()].filter(c => c.game.toLowerCase().includes(q)).sort((a, b) => a.game.localeCompare(b.game));
  return html`<div role="dialog" aria-label="${t("add_game")}"><h2>${t(ui.sheet === "priority" ? "priority_games" : "ignored_games")}</h2>${search(t("search_campaign"))}
    <div class="scroll">${games.length ? html`<div class="list">${games.map(c => html`<button class="row ${chosen.includes(c.game) ? "on" : ""}" style="width:100%" data-key="p${c.game}" data-act="${ui.sheet}" data-arg="${c.game}">${img(c.image, "art")}<span class="grow clip2">${c.game}</span><span class="tick">${icon("check", "sm")}</span></button>`)}</div>` : empty("twitch", t("start_to_see"))}</div><button class="btn primary wide" data-act="sheet">${t("done")}</button></div>`;
}

// ---------------------------------------------------------------- update window

function updateView() {
  const u = S.update, busy = u.phase === "downloading";
  return html`<div role="dialog" aria-modal="true" aria-label="${t("update_title")}"><button class="icon-btn close" data-act="closeUpdate" aria-label="${t("close")}">${icon("close")}</button>
    <div><h2>${t("update_title")}</h2><div class="muted small num">${t("update_version", u.version)}</div></div>
    ${u.notes.length > 0 && html`<ul>${u.notes.map(n => html`<li>${n}</li>`)}</ul>`}
    ${u.phase === "error" && html`<div class="bad small" role="alert">${t("update_failed", u.problem)}</div>`}
    <button class="btn wide" data-act="downloadUpdate" ${raw(busy ? "disabled" : "")}>${busy && html`<i style="width:${u.percent}%"></i>`}<span class="num">${busy ? t("downloading", u.percent + "%") : t({ ready: "install", error: "retry" }[u.phase] || "download")}</span></button></div>`;
}

// ---------------------------------------------------------------- actions

const copy = text => { engine.native ? engine.native.copy(text) : navigator.clipboard.writeText(text); toast(t("copied")); };
const set = patch => engine.call("settings.set", patch).then(s => { S.settings = s; render(); });
const nest = (path, value) => path.split(".").reduceRight((v, k) => ({ [k]: v }), value);
const flip = (list, item) => list.includes(item) ? list.filter(x => x !== item) : [...list, item];
const steamSet = patch => set({ steam: patch });

const ACTIONS = {
  go(page) {
    ui.page = page; ui.ach = null; ui.query = ""; ui.shown = 30; render(); document.getElementById("page").scrollTop = 0;
    // what is free shows before signing in too
    if (page === "stores" && S.stores.shops.some(s => !s.busy && Date.now() - s.checkedAt > 3600e3)) return engine.call("stores.refresh");
  },
  storesTab(v) { ui.stores = v; ui.query = ""; ui.shown = 30; }, library(id) { ui.library = id; ui.shown = 30; }, game(id) { ui.game = id; },
  autoClaim: (on, shop) => set({ stores: { [shop]: { autoClaim: on } } }),
  async shopLogin(shop) {
    if (engine.native) return engine.native.openStore(shop, "");
    ACTIONS.open(await engine.call("stores.loginUrl", { shop })); // on a computer: the browser, then its answer
    const code = prompt("authorizationCode / …?code=");
    if (code) await engine.call("stores.code", { shop, code });
  },
  shopLogout: shop => engine.call("stores.logout", { shop }),
  claim(arg) {
    const [shop, id] = arg.split("|"), s = S.stores.shops.find(x => x.id === shop);
    if (s.loggedIn && engine.native) return engine.native.openStore(shop, id);
    ACTIONS.open(s.offers.find(o => o.id === id).url);
  },
  open(url) { if (/^https:/.test(url)) engine.native ? engine.native.openUrl(url) : window.open(url, "_blank", "noopener"); },
  call(method) { return engine.call(method); },
  twitchTab(v) { ui.twitch = v; ui.query = ""; }, steamTab(v) { ui.steam = v; ui.query = ""; },
  async twitchLogin() {
    if (engine.native) return engine.native.twitchLogin(await engine.call("twitch.loginUrl"));
    const url = prompt("URL #access_token=…");
    if (url) await engine.call("twitch.token", { url });
  },
  twitchOn: on => set({ twitch: { enabled: on } }), dstOn: on => { if (on && !S.steam.loggedIn) { toast(t("d_needs_steam")); return ACTIONS.go("steam"); } return set({ dst: { enabled: on } }); }, dstOpen: on => set({ dst: { autoOpen: on } }),
  steamOn: on => steamSet(on ? { cards: true, hours: S.settings.steam.hoursApps.length > 0 } : { cards: false, hours: false }),
  steamCards: on => steamSet({ cards: on }), steamHours: on => steamSet({ hours: on }),
  filter(f) { ui.filters.has(f) ? ui.filters.delete(f) : ui.filters.add(f); ui.shown = 30; }, more() { ui.shown += 30; },
  openCampaign(id) { ui.open = ui.open === id ? null : id; },
  pauseCampaign(id) { return engine.call("twitch.pause", { id, paused: !S.settings.twitch.pausedCampaigns.includes(id) }); },
  priority: game => set({ twitch: { priority: flip(S.settings.twitch.priority, game) } }), exclude: game => set({ twitch: { exclude: flip(S.settings.twitch.exclude, game) } }),
  strategy: v => steamSet({ strategy: v }), persona: v => steamSet({ persona: v }), interval: v => steamSet({ queueMin: +v.split("-")[0], queueMax: +v.split("-")[1] }),
  skip: id => steamSet({ skipApps: flip(S.settings.steam.skipApps, +id) }),
  hoursGame(id) { const next = flip(S.settings.steam.hoursApps, +id); if (next.length <= 32) return steamSet({ hoursApps: next }); },
  customName: v => steamSet({ customName: v.trim() }),
  sleep(v) { ui.sleep = +v; return steamSet({ sleepUntil: +v ? Date.now() + v * 3600000 : 0 }); },
  async achievements(id) {
    ui.picked.clear(); ui.ach = { app: +id, name: (S.library.find(g => g.id === +id) || {}).name || "" }; render(); document.getElementById("page").scrollTop = 0;
    const mine = ui.ach;
    try { Object.assign(mine, await engine.call("steam.achievements", { app: +id, language: lang() === "pt-BR" ? "brazilian" : "english" })); } catch (e) { mine.error = e.message === "Fail" ? t("ach_none") : e.message; }
  },
  closeAch() { ui.ach = null; ui.picked.clear(); },
  pick(id) { ui.picked.has(id) ? ui.picked.delete(id) : ui.picked.add(id); },
  pickAll() { if (ui.picked.size) ui.picked.clear(); else ui.ach.achievements.forEach(a => !a.unlocked && !a.protected && ui.picked.add(a.id)); },
  async applyAch(unlock) {
    const n = ui.picked.size;
    if (!confirm(t("confirm_unlock", n))) return;
    const done = await engine.call("steam.setAchievements", { app: ui.ach.app, changes: Object.fromEntries([...ui.picked].map(id => [id, !!unlock])) });
    toast(t("changed_n", done)); await ACTIONS.achievements(ui.ach.app);
  },
  async queueAch() {
    const items = ui.ach.achievements.filter(a => ui.picked.has(a.id) && !a.unlocked).map(a => ({ app: ui.ach.app, game: ui.ach.name, id: a.id, name: a.name, icon: a.icon }));
    await engine.call("steam.queue", { items }); ui.picked.clear(); toast(t("queued_n", items.length));
  },
  sheet(name) { ui.sheet = name || null; ui.sheetQuery = ""; },
  async selftest() { ui.test = null; ui.sheet = "selftest"; render(); ui.test = await engine.call("diagnose"); },
  copyReport() { copy(ui.test.report); },
  connectKlei() { engine.native.connectKlei(); },
  openSteam() { engine.native ? engine.native.openSteam() : window.open("https://steamcommunity.com", "_blank", "noopener"); },
  async checkUpdate() { if (!await engine.call("update.check")) toast(t("up_to_date")); },
  downloadUpdate: () => engine.call("update.download"),
  closeUpdate() { S.update.show = false; return engine.call("update.close"); },
  battery() { engine.native && engine.native.batteryExemption(); },
  logoutTwitch: () => engine.call("twitch.logout"), logoutSteam: () => engine.call("steam.logout"),
  copyLog() { copy(S.log.map(l => l.join(" ")).join("\n")); },
  language: v => set({ language: v }), theme: v => set({ theme: v }), mode: v => set({ twitch: { priorityMode: v } }),
  set(value, path) { return set(nest(path, value)); },
  guard: form => engine.call("steam.code", { code: form.code.value }),
  password: form => { ui.account = form.account.value; ui.approve = true; return engine.call("steam.password", { account: form.account.value, password: form.password.value }); },
};
/** Android back button: true if the app handled it. */
window.openPage = page => { if (VIEWS[page]) { ui.page = page; if (S.settings) run("go", page); } };
window.goBack = () => {
  if (S.update.show) ACTIONS.closeUpdate(); else if (ui.sheet) ACTIONS.sheet(); else if (ui.ach) ACTIONS.closeAch(); else if (ui.page !== "home") ACTIONS.go("home"); else return false;
  render(); return true;
};

let toastTimer;
function toast(text) { const e = document.getElementById("toast"); e.textContent = text; e.classList.add("on"); clearTimeout(toastTimer); toastTimer = setTimeout(() => e.classList.remove("on"), 2600); }
async function run(name, ...args) { try { const r = ACTIONS[name](...args); render(); await r; render(); } catch (e) { toast(e.message); render(); } }

document.addEventListener("click", e => {
  if (e.target.id === "sheet") return run("sheet");
  const b = e.target.closest("[data-act]");
  if (b && !b.disabled) run(b.dataset.act, b.dataset.arg);
});
document.addEventListener("change", e => { const d = e.target.dataset; if (d.change) run(d.change, e.target.type === "checkbox" ? e.target.checked : e.target.value, d.arg); });
document.addEventListener("input", e => { const k = e.target.dataset.input; if (k) { ui[k] = e.target.value; ui.shown = 30; render(); } });
document.addEventListener("submit", e => { e.preventDefault(); run(e.target.dataset.submit, e.target); });
document.addEventListener("error", e => { if (e.target.tagName === "IMG") e.target.dataset.failed = ""; }, true);

// ---------------------------------------------------------------- render

const VIEWS = { home: homePage, twitch: twitchPage, steam: steamPage, stores: storesPage, games: gamesPage, settings: settingsPage };
let lastPage;
function render() {
  if (!S.settings || !S.steam || !S.twitch || !S.dst || !S.stores || !S.history) return;
  const root = document.documentElement;
  root.dataset.theme = S.settings.theme; root.lang = lang();
  const live = { twitch: S.twitch.running && S.twitch.channel, steam: S.steam.playing.kind !== "none", games: S.dst.status.code === "running" };
  patch(document.getElementById("nav"), String(html`${Object.keys(PAGES).map(p => html`<button data-act="go" data-arg="${p}" class="${p === ui.page ? "on" : ""} ${live[p] ? "live" : ""}" ${color(p)} ${raw(p === ui.page ? 'aria-current="page"' : "")}>${icon(PAGES[p])}<span>${TITLES[p] || t(p)}</span></button>`)}`));
  const page = document.getElementById("page");
  page.style.setProperty("--c", COLORS[ui.page] ? `var(--${COLORS[ui.page]})` : "var(--accent)");
  if (lastPage !== ui.page) { page.textContent = ""; lastPage = ui.page; }
  patch(page, String(VIEWS[ui.page]()));
  const sheet = document.getElementById("sheet");
  sheet.hidden = !ui.sheet;
  if (ui.sheet) patch(sheet, String(sheetView())); else sheet.textContent = "";
  const modal = document.getElementById("modal");
  modal.hidden = !S.update.show;
  if (S.update.show) patch(modal, String(updateView())); else modal.textContent = "";
}
let frame;
/** Password accepted, Steam wants the approval: go straight to its app (once per sign-in, only from this screen). */
function openForApproval() {
  const guard = S.steam && S.steam.guard;
  if (!ui.approve || !guard || !engine.native) return;
  ui.approve = false;
  if (guard.type === "confirm") engine.native.openSteam();
}
engine.listen((topic, data) => { S[topic] = data; if (topic === "steam") openForApproval(); if (!frame) frame = requestAnimationFrame(() => { frame = 0; render(); }); });
engine.call("state").then(all => { Object.assign(S, all); render(); });
