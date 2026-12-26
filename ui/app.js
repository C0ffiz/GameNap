"use strict";
// Screens. `S` holds the latest engine snapshots, `ui` what only the screen knows.
// Every change ends in render(), which patches the page in place.

/** Snapshots by topic. The first account of a service has plain topics (`steam`), the others numbered ones (`steam@2`). */
const ALL = window.ALL = { app: {}, settings: null, twitch: null, campaigns: [], channels: [], steam: null, library: [], dst: null, stores: null, storeLibrary: [], valorant: null, update: {}, history: null, log: [] };
const OWNER = { twitch: "twitch", campaigns: "twitch", channels: "twitch", steam: "steam", library: "steam", dst: "steam", valorant: "valorant" };
/** The account of each service that `S`, and every call to the engine, are about at this moment. */
const scope = { twitch: "", steam: "", valorant: "" };
const seat = (base, id) => id ? `${base}@${id}` : base, baseOf = key => key.split("@")[0], idOf = key => key.split("@")[1] || "";
/** The snapshots as the screens read them: always of the account in `scope`. */
const S = window.S = {};
for (const topic of Object.keys(ALL)) if (topic !== "settings") Object.defineProperty(S, topic, { set: v => { ALL[seat(topic, scope[OWNER[topic]])] = v; }, get: () => ALL[seat(topic, scope[OWNER[topic]])] || (topic === "campaigns" || topic === "channels" || topic === "library" ? [] : null) });
Object.defineProperty(S, "settings", { get: () => ALL.settings && Object.keys(scope).reduce((all, service) => scope[service] ? { ...all, ...(ALL.settings.own || {})[seat(service, scope[service])] } : all, ALL.settings) });
/** The account being drawn or acted on; empty outside of any. */
let here = "";
/** Draws, or starts an action, as one account: `S`, calls to the engine and what its part of the page remembers are its own. */
function within(key, block) {
  const service = baseOf(key), known = service in scope, before = scope[service], was = here;
  if (known) scope[service] = idOf(key);
  here = key;
  try { return block(); } finally { if (known) scope[service] = before; here = was; }
}
/** To go on as the same account after waiting for an answer. */
const keep = () => { const key = here; return block => key ? within(key, block) : block(); };
const plainCall = engine.call;
engine.call = (method, args = {}) => {
  const id = scope[OWNER[method === "settings.set" ? Object.keys(args)[0] : method.split(".")[0]]];
  return plainCall(method, id && args.account === undefined ? { ...args, account: id } : args);
};
const ui = { page: "home", sheet: null, sheetOf: "", sheetQuery: "", account: "", stores: "free", adding: null, buy: null, share: "", shareName: true };
/** What each account's part of a page remembers: several can be open at once, each on its own tab. */
const OWN = () => ({ twitch: "now", steam: "cards", val: "shop", filters: new Set(["active"]), query: "", open: null, shown: 30, ach: null, picked: new Set(), valWeapon: "", valOnly: "", valKind: "skin", aim: null, aimAt: "P", match: null, bundle: null, past: null, pastBy: "days", board: null, who: null, live: false, friends: false, valMatches: 15, valQueue: "", valAll: "", older: false, matchTab: "board", round: 0, step: 0, playing: 0, sleep: 0 });
const own = {}, box = () => own[here] || (own[here] = OWN());
for (const field of Object.keys(OWN())) Object.defineProperty(ui, field, { get: () => box()[field], set: v => { box()[field] = v; } });

const PAGES = { home: "home", twitch: "twitch", steam: "steam", stores: "stores", games: "games", settings: "gear" };
const TITLES = { twitch: "Twitch", steam: "Steam" }; // the rest is translated
// Shops that give games away (core: stores/Shop.kt) and games with a page of their own: a new one goes here.
const SHOPS = { epic: "Epic Games", gog: "GOG" };
const GAMES = { valorant: "VALORANT", dst: "Don't Starve Together" };
const COLORS = { twitch: "twitch", steam: "steam", stores: "stores", games: "accent", dst: "dst", valorant: "valorant", ...Object.fromEntries(Object.keys(SHOPS).map(id => [id, "stores"])) };
const color = page => COLORS[baseOf(page)] ? raw(`style="--c:var(--${COLORS[baseOf(page)]})"`) : "";
/** A service's icon in its square: the drawing in its colour, or a store's logo on grey. */
const storeBadge = id => html`<span class="shop">${logo(id)}</span>`;
const gameBadge = id => id === "dst" ? html`<span class="shop"><img src="https://cdn.cloudflare.steamstatic.com/steamcommunity/public/images/apps/322330/5176d189ff929acc8d29a2e5f0466e18798db436.ico" alt=""></span>` : html`<span class="shop" ${color(id)}><span style="color:var(--c);display:grid">${logo(id)}</span></span>`;
const badge = id => GAMES[id] ? gameBadge(id) : SHOPS[baseOf(id)] ? storeBadge(baseOf(id)) : html`<span class="svc" ${color(id)}>${icon(id)}</span>`;

// ---------------------------------------------------------------- pieces

const pageHead = (title, right = "") => html`<header class="row head"><h1 class="grow clip">${title}</h1>${right}</header>`;
const toggle = (checked, act, label, arg = "") => html`<span class="switch"><input type="checkbox" role="switch" aria-label="${label}" data-change="${act}" data-arg="${arg}" ${raw(checked ? "checked" : "")}><i></i></span>`;
const seg = (act, value, options) => html`<div class="seg ${options.length > 4 ? "many" : ""}" role="group">${options.map(([v, label]) => html`<button data-act="${act}" data-arg="${v}" class="${v === value ? "on" : ""}" aria-pressed="${v === value}">${label}</button>`)}</div>`;
const bar = (p, cls = "") => html`<div class="bar ${cls}"><i style="width:${Math.round(p * 1000) / 10}%"></i></div>`;
const img = (src, cls) => src ? html`<span class="frame ${cls}"><img class="${cls}" src="${src}" alt="" loading="lazy" decoding="async"></span>` : html`<span class="frame ${cls}"></span>`;
const setting = (label, hint, control) => html`<div class="row"><div class="grow"><div>${label}</div>${hint && html`<div class="muted small">${hint}</div>`}</div>${control}</div>`;
const empty = (name, text, action = "") => html`<div class="card empty">${icon(name)}<div>${text}</div>${action}</div>`;
const status = (prefix, s) => t(prefix + s.code, s.arg);

// ---------------------------------------------------------------- accounts

const SERVICES = { twitch: "Twitch", steam: "Steam", valorant: "VALORANT", ...SHOPS };
/** The accounts of a service (DST: Steam's), in the order they were added; `out`: its session ended and it must sign in again. */
function accounts(service) {
  if (service === "dst") service = "steam";
  const nick = id => ((ALL.settings.accounts || []).find(a => a.service === service && (a.id || "") === id) || {}).nick;
  if (SHOPS[service]) return ALL.stores.shops.filter(s => baseOf(s.id) === service && (s.loggedIn || s.user && s.problem === "signed_out")).map(s => ({ key: s.id, id: idOf(s.id), name: s.name || s.user || SHOPS[service], out: !s.loggedIn }));
  return ["", ...(ALL.settings.accounts || []).filter(a => a.service === service && a.id).map(a => a.id)].map(id => {
    const d = ALL[seat(service, id)];
    const known = d && (service === "steam" ? d.user.name : service === "twitch" ? d.user : d.name);
    return d && (d.loggedIn || known) && { key: seat(service, id), id, out: !d.loggedIn, name: nick(id) || known || SERVICES[service], face: service === "steam" ? d.user.avatar : service === "valorant" ? d.face : "" };
  }).filter(Boolean);
}
const hue = name => [...String(name)].reduce((h, c) => (h * 31 + c.codePointAt(0)) % 997, 7) % 6;
/** An account at a glance: its picture, or its initial in a colour of its own. */
const face = (a, cls = "") => a.face ? html`<img class="who ${cls}" src="${a.face}" alt="">` : html`<span class="who w${hue(a.name)} ${cls}" aria-hidden="true">${([...String(a.name || "?")][0]).toUpperCase()}</span>`;
const addAccount = service => html`<button class="icon-btn" data-act="addAccount" data-arg="${service}" aria-label="${t("add_account")}: ${SERVICES[service]}">${icon("userplus")}</button>`;
const addButton = (act, arg = "") => html`<button class="btn wide" data-act="${act}" data-arg="${arg}">${icon("userplus", "sm")}${t("add_account")}</button>`;
const signAgain = service => html`<button class="btn slim" data-act="signIn" data-arg="${seat(service, scope[service] || "")}">${t("sign_in")}</button>`;

/** What the user opened stays open, also after closing the app; `first` is how it starts. */
const isOpen = (key, first) => { const saved = (ALL.settings.open || {})[key]; return saved === undefined ? !!first : saved; };
function setOpen(key, on) {
  ALL.settings = { ...ALL.settings, open: { ...ALL.settings.open, [key]: on } };
  plainCall("ui.open", { key, on }).catch(() => {});
}
/** A drop-down: a line that opens to everything about it. The arrow points up when closed and down when open. */
function fold(key, { badge, title, line, control = "", body, first = false, attrs = "" }) {
  const on = isOpen(key, first), arg = `${key}|${on ? "" : 1}`;
  return html`<section class="fold ${on ? "open" : ""}" ${attrs} data-key="fold-${key}"><div class="row"><button class="row grow" data-act="fold" data-arg="${arg}" aria-expanded="${on}">${badge}<span class="grow"><h2 class="clip">${title}</h2><span class="muted small clip">${line}</span></span></button>${control}<button class="arrow" data-act="fold" data-arg="${arg}" tabindex="-1" aria-hidden="true">${icon(on ? "down" : "up")}</button></div>
    ${on && html`<div class="inside stack">${body()}</div>`}</section>`;
}
/** Everything of one account in a drop-down of its own. The only account of a service starts open. */
function accountFold(a, area, { line, control = () => "", body, again }) {
  return within(a.key, () => fold(`${area}:${a.id}`, {
    badge: face(a), title: a.name, line: a.out ? t("shop_signed_out") : line(), control: a.out ? "" : control(), first: accounts(baseOf(a.key)).length < 2, attrs: raw(`data-acc="${a.key}"`), body: a.out ? again : body,
  }));
}

// ---------------------------------------------------------------- home

/** One service: what it is doing (with a switch) and, while it runs, the thing being farmed. */
function serviceCard(id, name, line, control, now, page = id) {
  return html`<section class="card stack ${now ? "now" : ""}" ${color(id)} data-key="${id}">
    <div class="row"><button class="row grow" data-act="go" data-arg="${page}">${badge(id)}
      <span class="grow"><h2>${name}</h2><span class="muted small clip2">${line}</span></span></button>${control}</div>${now}</section>`;
}
const twitchLine = () => status("t_", S.twitch.status);
const steamLine = () => { const st = S.steam, p = st.playing; return st.blockedBy ? t("blocked", st.blockedBy) : p.kind !== "none" ? html`${t("k_" + p.kind)} · ${since(p.since)}` : status("s_", st.status); };
const dstLine = () => S.dst.running ? status("d_", S.dst.status) : t("d_stopped");
const twitchSwitch = () => toggle(S.settings.twitch.enabled, "twitchOn", "Twitch");
const steamSwitch = () => toggle(S.settings.steam.cards || S.settings.steam.hours, "steamOn", "Steam");
const dstSwitch = () => toggle(S.settings.dst.enabled, "dstOn", "Don't Starve Together");
function twitchDoing() {
  const drop = S.twitch.running && S.twitch.drops[0];
  return drop && html`<div class="row">${img(drop.rewards[0] ? drop.rewards[0].image : drop.gameImage, "thumb")}<div class="grow"><b class="clip">${drop.rewards.map(r => r.name).join(", ") || drop.name}</b><div class="muted small clip num">${drop.game} · ${t("remaining", fmt.minutes(drop.required - drop.minutes))}</div></div></div>${bar(drop.progress)}`;
}
function steamDoing() {
  const p = S.steam.playing, app = p.apps[0];
  return p.kind !== "none" && html`<div class="row">${app && img(app.image, "cover")}<div class="grow"><b class="clip">${app ? app.name : p.custom}</b><div class="muted small clip num">${p.kind === "cards" ? t("cards_left", S.steam.cards.total) : t("games_running", p.apps.length + (p.custom ? 1 : 0))}</div></div></div>`;
}
const dstDoing = () => S.dst.running && html`${bar(S.dst.timed / S.dst.limit)}<div class="row small muted num"><span class="grow">${t("week")}: ${S.dst.timed}/${S.dst.limit}</span><span>${t("resets")} ${until(S.dst.resetAt)}</span></div>`;
/** One account inside a service on the home screen: who, what it does, its switch; the name leads to its page. */
const homeRow = (id, a, line, control, now) => within(a.key, () => html`<div class="stack" data-acc="${a.key}" data-key="h${id}${a.id}"><div class="row"><button class="row grow" data-act="account" data-arg="${id}|${a.id}">${face(a)}<span class="grow"><b class="clip">${a.name}</b><span class="muted small clip">${a.out ? t("shop_signed_out") : line()}</span></span></button>${a.out ? signAgain(baseOf(a.key)) : control()}</div>${!a.out && now()}</div>`);
/** A platform or game on the home screen: closed, a summary; open, every account with its own switch. */
function homeService(id, name, line, control, now, on, signIn) {
  const list = accounts(id);
  if (!list.length) return serviceCard(id, name, t("s_signed_out"), signIn, "");
  const busy = list.filter(a => !a.out && within(a.key, on)).length, one = list.length === 1 && !list[0].out;
  return fold(`home:${id}`, {
    badge: badge(id), title: name, first: true, attrs: html`${color(id)} ${raw(busy ? 'data-on=""' : "")}`,
    line: one ? isOpen("home:" + id, true) ? t("one_account") : within(list[0].key, line) : html`${t("n_accounts", list.length)}${busy > 0 && (id === "valorant" ? ` · ${within(list.find(a => !a.out && within(a.key, on)).key, valorantLine)}` : ` · ${t(busy === 1 ? "one_on" : "n_on", busy)}`)}`,
    body: () => html`<div class="list">${list.map(a => homeRow(id, a, line, control, now))}</div>`,
  });
}
function homePage() {
  const h = S.history;
  const signIn = (act, arg = "") => html`<button class="btn slim" data-act="${act}" data-arg="${arg}">${t("sign_in")}</button>`;
  const busy = accounts("twitch").some(a => ALL[a.key].running) || accounts("steam").some(a => ALL[a.key].playing.kind !== "none" || ALL[seat("dst", a.id)].running);
  return html`${pageHead("GameNap")}${networkNote()}
    ${!busy && html`<div class="muted">${t("nothing_hint")}</div>`}
    <div class="services stack">
      ${homeService("twitch", "Twitch", twitchLine, twitchSwitch, twitchDoing, () => S.twitch.running, signIn("signIn", "twitch"))}
      ${homeService("steam", "Steam", steamLine, steamSwitch, steamDoing, () => S.steam.playing.kind !== "none", signIn("go", "steam"))}
      ${homeService("dst", "Don't Starve Together", dstLine, dstSwitch, dstDoing, () => S.dst.running, signIn("go", "steam"))}
      ${homeService("valorant", "VALORANT", valorantLine, () => "", valorantHome, () => wishedNow().length > 0, signIn("signIn", "valorant"))}
      ${Object.keys(SHOPS).some(id => accounts(id).length) ? Object.keys(SHOPS).map(shopHome)
    : serviceCard("stores", t("free_games_title"), t("shop_pitch"), signIn("go", "stores"), "")}
    </div>
    <section class="card stats num">
      ${[[h.drops, "drops"], [h.cards, "cards"], [fmt.hours(h.seconds / 3600), "hours"], [h.gifts, "gifts"], [h.games, "free_games"], [h.achievements, "achievements"]].map(([n, k]) => html`<div><b>${n}</b><span class="muted small">${t(k)}</span></div>`)}
    </section>
    <section class="stack"><h2>${t("activity")}</h2>
      ${h.events.length ? html`<div class="card flush list">${h.events.slice(0, 15).map(e => html`<div class="row">${e.image ? img(e.image, "thumb") : badge(e.service)}<div class="grow"><b class="clip2">${e.title}</b><div class="muted small clip">${t("kind_" + e.kind)}${e.detail && ` · ${e.detail}`}${e.account && ` · ${e.account}`}</div></div><span class="muted small">${fmt.ago(e.time)}</span></div>`)}</div>`
    : empty("trophy", t("no_activity"))}</section>`;
}
function valorantHome() {
  const shop = S.valorant.shop;
  return shop && shop.daily.length > 0 && html`<div class="today">${shop.daily.map(x => html`<span class="${x.wished ? "wished" : ""}" ${tierStyle(x.tier)}><img src="${x.image}" alt="${x.name}">${x.wished && icon("heart", "sm")}</span>`)}</div>`;
}
function shopHome(id) {
  const list = accounts(id), of = a => ALL.stores.shops.find(s => s.id === a.key);
  if (!list.length) return "";
  const line = shop => shop.offers.some(o => o.state === "claiming") ? t("o_claiming") : shopLine(shop), waiting = shop => shop.offers.find(needsYou), left = list.filter(a => waiting(of(a))).length;
  return fold(`home:${id}`, {
    badge: badge(id), title: SHOPS[id], first: true, attrs: html`${color(id)} ${raw(left ? 'data-on=""' : "")}`, line: list.length === 1 ? isOpen("home:" + id, true) ? t("one_account") : line(of(list[0])) : html`${t("n_accounts", list.length)}${left > 0 && ` · ${t("n_waiting", left)}`}`,
    body: () => html`<div class="list">${list.map(a => { const shop = of(a), o = waiting(shop); return html`<div class="stack" data-key="h${a.key}"><div class="row">${face(a)}<span class="grow"><b class="clip">${a.name}</b><span class="muted small clip">${a.out ? t("shop_signed_out") : line(shop)}</span></span>${a.out ? html`<button class="btn slim" data-act="signIn" data-arg="${a.key}">${t("sign_in")}</button>` : toggle(shop.auto, "autoClaim", `${t("auto_claim")}: ${a.name}`, a.key)}</div>
      ${o && html`<div class="row">${img(o.image, "cover")}<div class="grow"><b class="clip2">${o.title}</b><div class="muted small">${t("ends", fmt.date(o.end))}</div></div><button class="btn primary slim" data-act="claim" data-arg="${a.key}|${o.id}">${t("claim")}</button></div>`}</div>`; })}</div>`,
  });
}
const networkNote = () => S.app.blockedByNetwork && html`<div class="card note">${icon("alert", "sm")}<div>${t("network_blocked")}</div></div>`;

// ---------------------------------------------------------------- twitch

const twitchLogin = () => html`<section class="card empty now">${raw(`<span class="svc">${icon("twitch")}</span>`)}<div>${t("twitch_pitch")}</div><button class="btn primary wide" data-act="twitchLogin">${t("login_twitch")}</button></section>`;
function twitchPage() {
  const list = accounts("twitch");
  if (!list.length) return html`${pageHead("Twitch")}${twitchLogin()}`;
  return html`${pageHead("Twitch", addAccount("twitch"))}${networkNote()}${list.map(a => accountFold(a, "twitch", { line: twitchLine, control: twitchSwitch, again: twitchLogin, body: () => html`
    ${seg("twitchTab", ui.twitch, [["now", t("tab_now")], ["campaigns", t("tab_campaigns")], ["channels", t("tab_channels")]])}${{ now: twitchNow, campaigns: twitchCampaigns, channels: twitchChannels }[ui.twitch]()}` }))}`;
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
  const list = accounts("steam"), adding = ui.adding && ui.adding.service === "steam" ? seat("steam", ui.adding.id) : "";
  if (adding) return html`${pageHead(t("add_account"), html`<button class="icon-btn" data-act="stopAdding" aria-label="${t("cancel")}">${icon("close")}</button>`)}<div class="stack" data-acc="${adding}">${within(adding, steamLogin)}</div>`;
  if (!list.length) return html`${pageHead("Steam")}${steamLogin()}`;
  return html`${pageHead("Steam", addAccount("steam"))}${networkNote()}${list.map(a => accountFold(a, "steam", { line: steamLine, control: steamSwitch, again: steamLogin, body: () => ui.ach ? achievementsPage() : html`${steamPlaying()}
    ${seg("steamTab", ui.steam, [["cards", t("tab_cards")], ["hours", t("tab_hours")], ["achievements", t("tab_achievements")]])}${{ cards: steamCards, hours: steamHours, achievements: steamAchievements }[ui.steam]()}` }))}`;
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
  const shops = ALL.stores.shops, mine = Object.keys(SHOPS).flatMap(accounts), owner = mine.length > 0 || accounts("steam").length > 0, library = ui.stores === "library" && owner;
  return html`${pageHead(t("stores"), html`<button class="icon-btn" data-act="call" data-arg="stores.refresh" aria-label="${t("check_now")}">${icon("refresh")}</button>`)}${networkNote()}
    ${owner && seg("storesTab", ui.stores, [["free", t("tab_free")], ["library", t("tab_library")]])}
    ${library ? storeLibrary() : html`${storeAccounts(mine)}${freeGames(shops)}`}`;
}
/** Who claims by itself, and the one way in for any store. */
function storeAccounts(mine) {
  const line = shop => shop.busy ? t("checking") : shop.problem ? t("shop_" + shop.problem) : shop.nextCheck > Date.now() ? html`${t("next_check")} ${until(shop.nextCheck)}` : "";
  return html`<section class="card stack"><div><b>${t(mine.length ? "auto_claim" : "free_games_title")}</b><div class="muted small">${t(mine.length ? "auto_claim_hint" : "shop_pitch")}</div></div>
    ${mine.length > 0 && html`<div class="list">${mine.map(a => { const shop = ALL.stores.shops.find(s => s.id === a.key); return html`<div class="row" data-key="auto-${a.key}">${badge(a.key)}<div class="grow"><b class="clip">${a.name}</b>${shop.email && html`<div class="small clip">${shop.email}</div>`}<div class="${a.out ? "bad" : "muted"} small">${a.out ? t("shop_signed_out") : line(shop)}</div></div>${a.out ? html`<button class="btn slim" data-act="signIn" data-arg="${a.key}">${t("sign_in")}</button>` : toggle(shop.auto, "autoClaim", `${t("auto_claim")}: ${a.name}`, a.key)}</div>`; })}</div>`}
    <button class="btn ${mine.length ? "" : "primary"} wide" data-act="chooseService" data-arg="stores">${icon("userplus", "sm")}${t("add_account")}</button></section>`;
}
function offerTag(o) {
  const kind = { claimed: "good", owned: "good", claiming: "gold", needs_user: "gold", signed_out: "gold", unavailable: "bad", not_free: "bad" }[o.state] || "";
  return html`<span class="tag ${kind}">${t("o_" + o.state)}</span>`;
}
/** Every store's games in one list; the logo tells whose they are, and with more accounts each says how it stands. */
function freeGames(shops) {
  const price = o => o.price && html`<span class="old">${o.price}</span> `, all = new Map();
  for (const shop of shops) for (const o of shop.offers) {
    const id = baseOf(shop.id) + o.id;
    if (!all.has(id)) all.set(id, { id, store: baseOf(shop.id), of: [] });
    all.get(id).of.push({ ...o, shop });
  }
  // the one that still needs something speaks for the game
  const games = [...all.values()].map(g => ({ ...g, first: g.of.find(needsYou) || g.of.find(isFree) || g.of[0] })), upcoming = g => g.first.state === "upcoming";
  const now = games.filter(g => !upcoming(g)).sort((a, b) => isFree(b.first) - isFree(a.first)), soon = games.filter(upcoming).sort((a, b) => a.first.start - b.first.start);
  const waiting = shops.some(s => !s.checkedAt && !s.problem);
  const button = (o, name) => (!o.shop.loggedIn || needsYou(o)) && html`<button class="btn ${o.shop.loggedIn ? "primary" : ""} ${name ? "slim" : "wide"}" data-act="claim" data-arg="${o.shop.id}|${o.id}">${t(o.shop.loggedIn ? "claim" : "see_store")}</button>`;
  const why = o => o.state === "needs_user" && html`<div class="muted small">${t(["captcha", "terms", "age", "pin", "base_game", "security"].includes(o.detail) ? "u_" + o.detail : "u_other")}</div>`;
  return html`${now.map(({ id, store, of, first: o }) => html`<section class="card stack ${isFree(o) ? "now" : ""}" ${color(store)} data-key="o${id}">${img(o.image, "poster")}
      <div class="row top">${badge(store)}<div class="grow"><h2 class="clip2">${o.title}</h2><div class="muted small">${price(o)}${t("free")} · ${t("ends", fmt.date(o.end))}</div></div>${of.length === 1 && offerTag(o)}</div>
      ${of.length === 1 ? html`${why(o)}${button(o)}` : html`<div class="list">${of.map(x => html`<div class="stack tight" data-key="w${x.shop.id}"><div class="row">${face({ name: x.shop.name }, "tiny")}<span class="grow clip">${x.shop.name}</span>${button(x, true) || offerTag(x)}</div>${why(x)}</div>`)}</div>`}</section>`)}
    ${!games.length && empty("stores", t(waiting ? "loading" : shops.every(s => s.problem) ? "shop_error" : "nothing_free"))}
    ${soon.length > 0 && html`<section class="stack"><h2>${t("soon_free")}</h2><div class="card flush list">${soon.map(({ first: o }) => html`<div class="row" data-key="s${o.id}">${img(o.image, "cover")}<div class="grow"><b class="clip2">${o.title}</b><div class="muted small">${price(o)}${t("starts", fmt.date(o.start))}</div></div></div>`)}</div></section>`}`;
}
/** Every account of every store with its games, A to Z, each in a drop-down. Sorted again only when a list changes. */
const LIBRARIES = { ...SHOPS, steam: "Steam" };
const sorted = new Map();
function gamesOf(a, store) {
  const from = store === "steam" ? ALL[seat("library", a.id)] || [] : ALL.storeLibrary, saved = sorted.get(a.key);
  if (saved && saved.from === from) return saved.games;
  const byName = new Intl.Collator(undefined, { sensitivity: "base", numeric: true }).compare;
  const games = (store === "steam" ? from.map(g => ({ id: g.id, title: g.name, image: g.image, minutes: g.minutes, added: 0 })) : from.filter(g => g.shop === a.key)).sort((x, y) => byName(x.title, y.title));
  sorted.set(a.key, { from, games });
  return games;
}
function storeLibrary() {
  const all = Object.keys(LIBRARIES).flatMap(store => accounts(store).map(a => ({ a, store, games: gamesOf(a, store) }))), q = ui.query.trim().toLowerCase();
  const waiting = l => l.store === "steam" ? !ALL[l.a.key].online : ALL.stores.shops.some(s => s.id === l.a.key && s.busy);
  const shown = all.map(l => ({ ...l, found: q ? l.games.filter(g => g.title.toLowerCase().includes(q)) : l.games })).filter(l => !q || l.found.length);
  const count = n => n === 1 ? t("game_1") : t("game_n", fmt.number(n));
  const rows = l => !l.found.length ? html`<div class="muted">${t(waiting(l) ? "loading" : "store_library_empty")}</div>` : html`<div class="list">${l.found.slice(0, ui.shown).map(g => html`<div class="row" data-key="l${g.id}">${img(g.image, "cover")}<div class="grow"><div class="clip2">${g.title}</div><div class="muted small num clip">${[g.minutes > 0 && `${fmt.hours(g.minutes / 60)} h`, g.added > 0 && t("added", new Date(g.added).toLocaleDateString(lang()))].filter(Boolean).join(" · ")}</div></div></div>`)}</div>${l.found.length > ui.shown && html`<div data-more></div>`}`;
  return html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search_n_games", fmt.number(all.reduce((n, l) => n + l.games.length, 0)))}" value="${ui.query}" data-input="query" data-keep></div>
    ${shown.length ? shown.map(l => within(`lib-${l.a.key}`, () => fold(q ? `found:${l.a.key}` : `lib:${l.a.key}`, { badge: badge(l.store), title: l.a.name, line: `${LIBRARIES[l.store]} · ${count(l.found.length)}`, first: q || all.length === 1, attrs: html`${color(l.store)} ${raw(`data-acc="lib-${l.a.key}"`)}`, body: () => rows(l) })))
    : empty("search", t("no_match"))}`;
}
/** Long lists grow while scrolling: every row is there without drawing hundreds at once. */
function growList() {
  let grew = false;
  for (const end of document.querySelectorAll("[data-more]")) if (end.getBoundingClientRect().top < innerHeight * 2) { as(end, () => { ui.shown += 60; }); grew = true; }
  if (grew) render();
}
document.getElementById("page").addEventListener("scroll", growList, { passive: true });

// ---------------------------------------------------------------- games

/** One line per game; it opens to everything about it. */
function gamesPage() {
  const body = { valorant: valorantPage, dst: dstPage }, line = { valorant: valorantLine, dst: dstLine };
  // closed, one line tells about everybody: what stands out, or how many there are
  const about = id => {
    const list = accounts(id).filter(a => !a.out);
    if (!list.length) return t("s_signed_out");
    if (list.length === 1) return isOpen("game:" + id) ? list[0].name : within(list[0].key, line[id]);
    const wished = id === "valorant" && list.map(a => ({ a, x: within(a.key, wishedNow)[0] })).find(w => w.x);
    // the header stays on top while an account scrolls: with one open, say which
    const open = isOpen("game:" + id) ? list.filter(a => isOpen(`${id}:${a.id}`)) : [];
    return open.length ? open.map(a => a.name).join(", ") : wished ? `${t("v_wish_in_shop", wished.x.name)} · ${wished.a.name}` : t("n_accounts", list.length);
  };
  return html`${pageHead(t("games"))}${networkNote()}${Object.keys(GAMES).map(id => fold("game:" + id, { badge: gameBadge(id), title: GAMES[id], line: about(id), attrs: color(id), body: body[id] }))}`;
}

// ---------------------------------------------------------------- Valorant

const wishedNow = () => S.valorant.shop ? [...S.valorant.shop.daily, ...S.valorant.shop.night, ...S.valorant.shop.accessories].filter(x => x.wished) : [];
function valorantLine() {
  const v = S.valorant;
  if (!v.loggedIn) return t("s_signed_out");
  if (v.problem) return t(v.problem === "signed_out" ? "shop_signed_out" : v.problem === "maintenance" ? "v_maintenance" : "shop_error");
  const wished = wishedNow(), blocked = v.penalties.find(p => p.blocks);
  if (blocked) return html`<span class="bad">${penaltyName(blocked)}${blocked.ends > 0 && !blocked.permanent && html` · ${until(blocked.ends)}`}</span>`;
  return wished.length ? t("v_wish_in_shop", wished[0].name) : v.rank && v.rank.now.name ? html`${v.rank.now.name} · ${v.rank.rr} RR` : v.shop ? html`${t("v_new_shop")} ${until(v.shop.dailyEnds)}` : t("loading");
}
const penaltyName = p => p.kind === "queue" && p.queues.length ? t("p_queue_of", p.queues.map(queue).join(", ")) : t(p.kind === "ban" && p.permanent ? "p_ban_forever" : "p_" + p.kind);
/** What keeps the account from playing: nothing else on the page matters as much. */
const penaltyCard = p => html`<section class="card stack ${p.blocks ? "alarm" : ""}" data-key="p${p.id}"><div class="row">${icon(p.blocks ? "lock" : "alert")}<div class="grow"><b>${penaltyName(p)}</b><div class="muted small">${[p.why && t("p_why", p.why), p.games > 0 && t("p_games", p.games)].filter(Boolean).join(" · ") || t("p_no_reason")}</div></div>
      ${p.ends > 0 && !p.permanent && html`<div style="text-align:right"><b class="num">${until(p.ends)}</b><div class="muted small num">${fmt.date(p.ends)}</div></div>`}</div></section>`;
const vicon = c => { const v = S.valorant, id = { "85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741": "vp", "e59aa87c-4cbf-517a-5983-6e81511be9b7": "rp", "85ca954a-41f2-ce94-9b45-8ca3dd39a00d": "kc" }[c] || c; return v.icons[id] && html`<img src="${v.icons[id]}" alt="${id.toUpperCase()}">`; };
const tierStyle = id => { const tier = S.valorant.tiers[id]; return tier && /^#[0-9a-f]{6}$/i.test(tier.color) ? raw(`style="--t:${tier.color}"`) : ""; };
function saleCard(x) {
  const isSkin = x.kind === "skin", wished = S.valorant.wishlist.includes(x.id);
  return html`<div class="skin" ${tierStyle(x.tier)} data-key="v${x.id}">${x.owned && html`<span class="own">${icon("check", "sm")}</span>`}
    ${x.image ? html`<img src="${x.image}" alt="" loading="lazy">` : x.kind === "title" ? "" : html`<span class="noimg"></span>`}
    ${isSkin ? html`<button class="clip2 small" data-act="skin" data-arg="${x.id}"><b>${x.name}</b></button>` : html`<b class="clip2 small">${x.name}</b>`}
    <span class="row price"><span class="vp num small muted grow">${!x.plain && vicon(x.currency || "vp")}${x.was > x.cost && html`<span class="old">${fmt.number(x.was)}</span>`}<span class="${x.was > x.cost ? "off" : ""}">${x.cost ? fmt.number(x.cost) : x.was ? t("free") : x.price ? `≈ ${fmt.number(x.price)}` : x.plain ? "" : "–"}</span></span>
      ${html`<button class="icon-btn heart ${wished ? "on" : ""}" data-act="wish" data-arg="${x.id}" aria-pressed="${wished}" aria-label="${t("v_wish")}: ${x.name}">${icon("heart", "sm")}</button>`}</span>
    ${x.canBuy && !x.owned && html`<button class="btn slim wide" data-act="wantBuy" data-arg="${x.id}|${x.cost}" aria-label="${t("buy")}: ${x.name}">${t("buy")}</button>`}</div>`;
}
/** The last word before spending: what, on which account, and what is left after. */
function buySheet() {
  const x = ui.buy, v = S.valorant, wallet = { "85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741": "vp", "85ca954a-41f2-ce94-9b45-8ca3dd39a00d": "kc" }[x.currency], have = v.wallet[wallet] || 0, left = have - x.cost;
  const line = (label, n, cls = "") => html`<div class="row"><span class="grow">${label}</span><b class="vp num ${cls}">${vicon(x.currency)}${fmt.number(n)}</b></div>`;
  return html`<div role="dialog" aria-label="${t("buy")}"><div class="row"><div class="grow"><h2 class="clip2">${x.name}</h2><div class="muted small clip">${t("buy_for", `${v.name}#${v.tag}`)}</div></div><button class="icon-btn" data-act="sheet" aria-label="${t("cancel")}">${icon("close")}</button></div>
    <div class="scroll stack">${x.image && html`<img src="${x.image}" alt="" style="width:100%;height:120px;object-fit:contain;background:none">`}
      <div class="card flush list">${line(t("price"), x.cost)}${line(t("balance"), have)}${left >= 0 && line(t("after_buying"), left)}</div>
      ${left < 0 ? html`<div class="bad small">${t("x_buy_balance")}</div>` : html`<div class="muted small">${t("buy_note")}${wallet === "kc" && ` ${t("buy_note_kc")}`}</div>`}</div>
    <button class="btn primary wide" data-act="buy" ${raw(x.busy || left < 0 ? "disabled" : "")}>${x.busy ? `${t("buying")}…` : t("buy_now", `${fmt.number(x.cost)} ${wallet === "vp" ? "VP" : t("credits")}`)}</button></div>`;
}
const valorantCard = v => html`<section class="vcard">${v.card && html`<img src="${v.card}" alt="">`}<div class="stack"><div class="row"><div class="grow"><h2 class="clip">${v.rank && v.rank.now.name || t("v_unranked")}</h2><div class="muted small clip">${[v.rank ? `${v.rank.rr} RR` : "", v.level ? t("v_level", v.level) : "", v.title].filter(Boolean).join(" · ")}</div></div>
      ${v.rank && v.rank.now.icon && html`<img class="rank" src="${v.rank.now.icon}" alt="">`}</div>
      <div class="money num small"><span>${vicon("vp")}${fmt.number(v.wallet.vp)}</span><span>${vicon("rp")}${fmt.number(v.wallet.rp)}</span><span>${vicon("kc")}${fmt.number(v.wallet.kc)}</span></div></div></section>`;
const valorantLogin = () => html`<section class="card stack now"><div class="row">${gameBadge("valorant")}<div class="grow">${t("v_pitch")}</div></div>
      ${S.valorant.problem === "signed_out" && html`<div class="bad small">${t("shop_signed_out")}</div>`}
      <button class="btn primary wide" data-act="valorantLogin">${t("v_login")}</button></section><div class="note">${icon("alert", "sm")}<div>${t("v_risk")}</div></div>`;
function valorantPage() {
  const list = accounts("valorant");
  if (!list.length) return valorantLogin();
  return html`${list.map(a => accountFold(a, "valorant", { line: () => html`${a.name !== S.valorant.name && S.valorant.name}<span class="tagline">#${S.valorant.tag}</span> · ${valorantLine()}`, again: valorantLogin, body: () => html`${valorantCard(S.valorant)}
    ${S.valorant.penalties.map(penaltyCard)}
    ${S.valorant.mail.some(m => m.new) && html`<button class="card row" style="width:100%" data-act="mail">${icon("mail")}<b class="grow">${t("m_new", S.valorant.mail.filter(m => m.new).length)}</b>${icon("chevron", "sm")}</button>`}
    ${S.valorant.problem && html`<div class="card note">${icon("alert", "sm")}<div>${valorantLine()}</div></div>`}
    ${ui.friends ? valFriends() : ui.live ? ui.who ? valWho() : valLive() : html`<div class="doors">${doorway("live", "play", t("e_title"), LOUD.includes(S.valorant.live.phase) ? livePhase() : t("e_pitch"), LOUD.includes(S.valorant.live.phase))}${doorway("friends", "users", t("f_title"), S.valorant.friends.unread ? t("f_unread", S.valorant.friends.unread) : S.valorant.friends.phase === "on" ? t("f_online", S.valorant.friends.list.filter(present).length) : t("f_pitch"), S.valorant.friends.unread > 0)}</div>
    ${seg("valTab", ui.val, [["shop", t("v_shop")], ["gear", t("v_gear")], ["career", t("v_career")], ["pass", t("v_pass")], ["skins", t("v_skins")]])}${{ shop: valShop, gear: valGear, career: valCareer, pass: valPass, skins: valSkins }[ui.val]()}`}` }))}${addButton("addAccount", "valorant")}`;
}
const shareButton = kind => html`<button class="icon-btn" data-act="share" data-arg="${kind}" aria-label="${t("share")}">${icon("share", "sm")}</button>`;
const timed = (title, ends, right = "") => html`<div class="row"><h2 class="grow">${title}</h2>${right}<span class="timed muted small num">${icon("clock", "sm")}${until(ends)}</span></div>`;
function valShop() {
  const v = S.valorant, shop = v.shop, s = S.settings.valorant;
  if (ui.past) return valPast();
  if (!shop) return empty("bag", t(v.busy.includes("shop") ? "loading" : "shop_error"));
  return html`<section class="stack">${timed(t("v_daily"), shop.dailyEnds, shop.daily.length > 0 && shareButton("shop"))}${shop.daily.length ? html`<div class="skins">${shop.daily.map(saleCard)}</div>` : empty("refresh", t("loading"))}</section>
    ${shop.night.length > 0 && html`<section class="stack">${timed(t("v_night"), shop.nightEnds, shareButton("night"))}<div class="skins">${shop.night.map(saleCard)}</div></section>`}
    ${shop.bundles.map(b => html`<section class="card stack" data-key="b${b.id}">${timed(b.name, b.ends)}${b.image && html`<img class="bundle" src="${b.image}" alt="" loading="lazy">`}
      <div class="vp num">${vicon("vp")}${b.was > b.cost && html`<span class="old muted">${fmt.number(b.was)}</span>`}<b>${fmt.number(b.cost)}</b></div>
      ${ui.bundle === b.id ? html`<div class="skins">${b.items.map(saleCard)}</div>` : html`<button class="btn slim" data-act="bundle" data-arg="${b.id}">${t("v_items", b.items.length)}</button>`}</section>`)}
    ${shop.accessories.length > 0 && html`<section class="stack">${timed(t("v_accessories"), shop.accessoriesEnd)}<div class="skins">${shop.accessories.map(saleCard)}</div></section>`}
    <section class="card flush list">${[["wishlist", "v_tell_wish"], ["daily", "v_tell_daily"], ["night", "v_tell_night"]].map(([k, label]) => setting(t(label), "", toggle(s[k], "set", t(label), "valorant." + k)))}</section>
    ${v.days > 0 && html`<button class="btn wide" data-act="past">${icon("clock", "sm")}${t("v_history")}</button>`}`;
}
/** Every shop seen on this phone, by day, by week or by skin. */
function valPast() {
  const x = ui.past, q = ui.query.trim().toLowerCase(), day = d => new Date(d + "T12:00").toLocaleDateString(lang(), { weekday: "short", day: "2-digit", month: "short" }), has = i => !q || i.name.toLowerCase().includes(q);
  const back = html`<div class="row"><button class="icon-btn" data-act="closePast" aria-label="${t("back")}">${icon("back")}</button><h2 class="grow">${t("v_history")}</h2></div>${seg("pastBy", ui.pastBy, [["days", t("h9_days")], ["skins", t("h9_skins")], ["weeks", t("v_accessories")]])}`;
  if (!x.days) return html`${back}${empty("refresh", t("loading"))}`;
  const list = ui.pastBy === "skins" ? x.skins.filter(has) : x[ui.pastBy].map(d => ({ ...d, items: d.items.filter(has) })).filter(d => d.items.length);
  const item = i => html`<div class="row small" data-key="i${i.id}" ${tierStyle(i.tier)}>${i.image ? html`<img class="cover" style="background:none;object-fit:contain" src="${i.image}" alt="" loading="lazy">` : html`<span class="frame cover"></span>`}<b class="grow clip2">${i.name}</b>${i.times ? html`<span class="num" style="text-align:right"><b>${i.times}×</b><span class="muted small" style="display:block">${day(i.last)}</span></span>` : ""}</div>`;
  return html`${back}<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search")}" value="${ui.query}" data-input="query" data-keep></div>
    ${!list.length ? empty("search", t("no_match")) : ui.pastBy === "skins" ? html`<section class="card flush list">${list.slice(0, ui.shown).map(item)}</section>` : list.slice(0, ui.shown).map(d => html`<section class="stack" data-key="d${d.day}"><div class="muted small">${ui.pastBy === "weeks" ? t("h9_until", day(d.day)) : day(d.day)}</div><div class="card flush list">${d.items.map(item)}</div></section>`)}
    ${list.length > ui.shown && html`<div data-more></div>`}`;
}
/** A picture to send: what is on it, made to fit the screen because the phone photographs it. */
function shareSheet() {
  const v = S.valorant, kind = ui.share, r = v.rank, m = ui.match, head = (title, sub) => html`<div class="row"><div class="grow"><b style="font-size:19px">${title}</b><div class="small dim2">${sub}</div></div><span class="mark">GameNap</span></div>`;
  const mine = ui.shareName ? `${v.name}#${v.tag}` : "", today = new Date().toLocaleDateString(lang(), { day: "2-digit", month: "long" }), under = extra => [mine, extra].filter(Boolean).join(" · ");
  const tile = (x, foot) => html`<div class="skin" ${tierStyle(x.tier)}>${x.image && html`<img src="${x.image}" alt="">`}<b class="clip2 small">${x.name}</b>${foot && html`<span class="small num vp">${foot}</span>`}</div>`;
  const guns = () => { const all = v.loadout.guns, own = all.filter(g => g.tier); return [...own, ...all.filter(g => !g.tier)].slice(0, 9); };
  const card = { shop: () => html`${head(t("s9_shop"), under(today))}<div class="skins two">${v.shop.daily.map(x => tile(x, html`${vicon(x.currency)}${fmt.number(x.cost)}`))}</div>`,
    night: () => html`${head(t("v_night"), under(today))}<div class="skins two">${v.shop.night.map(x => tile(x, html`${vicon(x.currency)}<span class="old">${fmt.number(x.was)}</span> ${fmt.number(x.cost)}`))}</div>`,
    rank: () => html`${head(r.now.name || t("v_unranked"), under(`${r.rr} RR`))}<div class="row" style="justify-content:center;gap:26px"><img class="big" src="${r.now.icon}" alt="">${r.acts[0] ? actTriangle(r.acts[0].colors) : ""}</div><div class="card stats num">${[[`${r.wins}/${r.games}`, "v_winrate"], [r.games ? Math.round(r.wins * 100 / r.games) + "%" : "–", "s9_rate"], [r.peak.name || "–", "v_peak"]].map(([x, k]) => html`<div><b style="font-size:17px">${x}</b><span class="small dim2">${t(k)}</span></div>`)}</div>`,
    gear: () => html`${head(t("v_gear"), under(v.title))}<div class="skins three">${guns().map(g => tile(g))}</div>`,
    match: () => { const me = m.teams.flatMap(x => x.players).find(p => p.me), us = m.teams.find(x => x.mine) || m.teams[0], them = m.teams.find(x => !x.mine); return html`${head(`${m.map}${them ? ` · ${us.rounds}–${them.rounds}` : ""}`, under(`${queue(m.queue)} · ${fmt.date(m.start)}`))}<div class="row"><img class="big" src="${me.agentImage}" alt=""><div class="grow"><b style="font-size:26px" class="num">${me.kills}/${me.deaths}/${me.assists}</b><div class="${us.won ? "good" : "bad"}">${them ? t(us.won ? "s9_won" : "s9_lost") : ""}</div></div></div><div class="card stats num">${[[me.score, "c_acs"], [me.damage, "c_adr"], [me.headshots + "%", "v_hs"]].map(([x, k]) => html`<div><b>${x}</b><span class="small dim2">${t(k)}</span></div>`)}</div>`; } }[kind];
  return html`<div role="dialog" aria-label="${t("share")}"><div class="row"><h2 class="grow">${t("share")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div><div class="sharecard stack">${card()}</div>
    ${setting(t("s9_name"), "", toggle(ui.shareName, "shareName", t("s9_name")))}<button class="btn primary wide" data-act="sendCard">${t("share")}</button></div>`;
}
/** The hour only matters for today's matches. */
const shortAgo = ms => Date.now() - ms < 86_400_000 ? fmt.ago(ms) : new Date(ms).toLocaleDateString(lang(), { day: "2-digit", month: "2-digit" });
const queue = q => TEXT["q_" + (q || "custom")] ? t("q_" + (q || "custom")) : q;
/** The act's triangle: one small triangle per win, the best ranks on top. */
function actTriangle(colors) {
  const rows = Math.min(7, Math.max(3, Math.ceil(Math.sqrt(colors.length)))), w = 100 / rows, h = 87 / rows, parts = [];
  for (let r = 0; r < rows; r++) for (let k = 0; k < 2 * r + 1; k++) {
    const x = 50 - (r + 1) * w / 2 + k * w / 2, y = r * h, f = n => n.toFixed(1);
    parts.push(html`<path d="${k % 2 ? `M${f(x)} ${f(y)}h${f(w)}l${f(-w / 2)} ${f(h)}z` : `M${f(x)} ${f(y + h)}h${f(w)}l${f(-w / 2)} ${f(-h)}z`}" fill="${colors[parts.length] || "transparent"}"/>`);
  }
  return html`<svg class="act" viewBox="-1 -1 102 90" aria-hidden="true">${parts}</svg>`;
}
/** What the engine adds up for each account and mode, asked again when a match arrives. */
const careers = {};
function careerStats() {
  const v = S.valorant, mine = careers[here] || (careers[here] = { key: "", data: null }), key = [ui.valQueue, lang(), v.played, v.matches.map(m => m.id + m.partial + m.rr).join()].join("|");
  if (mine.key !== key) { mine.key = key; const queue = ui.valQueue; engine.call("valorant.stats", { queue }).then(x => { if (mine.key === key) { mine.data = x; render(); } }).catch(() => { mine.key = ""; }); }
  return mine.data;
}
const ratio = n => n.toLocaleString(lang(), { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const winRate = x => x.decided ? Math.round(x.won * 100 / x.decided) + "%" : "–";
/** Best agents, maps or weapons: three, or all. */
function topList(key, title, list, row) {
  const all = ui.valAll === key;
  return list.length > 0 && html`<section class="stack"><div class="row"><h2 class="grow">${title}</h2>${list.length > 3 && html`<button class="btn slim" data-act="valAll" data-arg="${key}">${t(all ? "less" : "more")}</button>`}</div><div class="card flush list">${list.slice(0, all ? 60 : 3).map(row)}</div></section>`;
}
const played = x => html`<div class="row" data-key="g${x.name}">${img(x.image, "thumb")}<span class="grow"><b class="clip">${x.name}</b><span class="muted small clip num">${t("n_games", x.games)} · ${x.score} ACS · ${x.headshots}% HS</span></span><span class="num" style="text-align:right"><b>${winRate(x)}</b><span class="muted small" style="display:block">${ratio(x.kd)} K/D</span></span></div>`;
const meansName = w => w.name || t("w_" + (w.kind || "other"));
function rankCard(r) {
  const p = r.points, low = Math.min(...p), high = Math.max(...p), span = Math.max(20, high - low);
  return html`<section class="card stack"><div class="row">${r.now.icon ? html`<img class="art" style="background:none;object-fit:contain" src="${r.now.icon}" alt="">` : ""}<div class="grow"><h2 class="clip">${r.now.name || t("v_unranked")}</h2><div class="muted small num">${r.rr} RR${r.games > 0 && ` · ${t("v_wins", `${r.wins}/${r.games}`)}`}</div></div>
      ${r.peak.name && html`<div style="text-align:right;max-width:36%"><div class="muted small">${t("v_peak")}</div><b class="small">${r.peak.name}</b><div class="muted small clip">${r.peakSeason}</div></div>`}</div>
      ${p.length > 1 && html`<svg class="chart" viewBox="0 0 100 40" preserveAspectRatio="none" role="img" aria-label="RR"><polyline points="${p.map((y, i) => `${(i * 100 / (p.length - 1)).toFixed(1)},${(38 - (y - low) * 36 / span).toFixed(1)}`).join(" ")}"/></svg><div class="muted small">${t("v_chart", p.length)}</div>`}</section>`;
}
const actsRow = (r, right = "") => r.acts.length > 0 && html`<section class="stack"><div class="row"><h2 class="grow">${t("c_acts")}</h2>${right}</div><div class="acts line">${r.acts.map(a => html`<div class="card" data-key="t${a.name}">${actTriangle(a.colors)}<b class="small clip">${a.rank.name || t("v_unranked")}</b><div class="muted small clip">${a.name}</div><div class="muted small num clip">${a.wins}/${a.games} · ${a.games ? Math.round(a.wins * 100 / a.games) : 0}%${a.place > 0 && ` · #${a.place}`}</div></div>`)}</div></section>`;
const matchRow = m => m.partial ? html`<div class="row match ${m.rr > 0 ? "won" : m.rr < 0 ? "" : "none"}" data-key="m${m.id}">${img(m.mapImage, "thumb")}<span class="grow"><b class="clip">${m.map}</b><span class="muted small clip">${queue(m.queue)} · ${shortAgo(m.start)}</span></span>
      <b class="num small ${m.rr > 0 ? "good" : m.rr < 0 ? "bad" : "muted"}">${m.rr > 0 ? "+" : ""}${m.rr} RR</b></div>` : html`<button class="row match ${!m.teams || m.draw ? "none" : m.won ? "won" : ""}" style="width:100%" data-key="m${m.id}" data-act="match" data-arg="${m.id}">${img(m.agentImage, "thumb")}<span class="grow"><b class="clip">${m.map}</b><span class="muted small clip">${queue(m.queue)} · ${shortAgo(m.start)}${m.party > 1 && ` · ${t("party_of", m.party)}`}</span></span>
      <span class="num" style="text-align:right"><b>${m.teams ? `${m.us}–${m.them}` : ""}</b>${m.rr != null && html` <span class="small ${m.rr > 0 ? "good" : m.rr < 0 ? "bad" : "muted"}">${m.rr > 0 ? "+" : ""}${m.rr}</span>`}<span class="muted small" style="display:block">${m.kills}/${m.deaths}/${m.assists}</span></span></button>`;
function valCareer() {
  const v = S.valorant, r = v.rank;
  if (ui.match && !ui.who) return valMatch();
  if (ui.who) return valWho();
  if (ui.board) return valBoard();
  const c = careerStats();
  return html`${r ? rankCard(r) : empty("trophy", t(v.busy.includes("career") ? "loading" : "shop_error"))}
    ${r && actsRow(r, shareButton("rank"))}<button class="btn wide" data-act="board">${icon("trophy", "sm")}${t("r_title")}</button>
    ${c && c.queues.length > 1 && html`<div class="chips line">${["", ...c.queues].map(q => html`<button class="chip ${ui.valQueue === q ? "on" : ""}" aria-pressed="${ui.valQueue === q}" data-act="valQueue" data-arg="${q}">${q ? queue(q) : t("all")}</button>`)}</div>`}
    ${c && c.games > 0 && html`<section class="card stats num">${[[winRate(c), "v_winrate"], [ratio(c.kd), "v_kd"], [c.headshots + "%", "v_hs"], [c.score, "c_acs"], [c.damage, "c_adr"], [`${c.firsts}/${c.firstDeaths}`, "c_firsts"]].map(([x, k]) => html`<div><b>${x}</b><span class="muted small">${t(k)}</span></div>`)}</section>
      <section class="card flush list">${[["c_streak", c.streak ? html`<b class="${c.winning ? "good" : "bad"}">${t(c.winning ? "c_winning" : "c_losing", c.streak)}</b>` : "–"], ["c_kda", `${fmt.number(c.kills)}/${fmt.number(c.deaths)}/${fmt.number(c.assists)}`], ["c_best", `${t("c_kills", c.best.kills)}${c.best.round > 2 ? ` · ${c.best.round >= 5 ? "Ace" : t("c_round", c.best.round)}` : ""}`], ["c_time", `${fmt.hours(c.minutes / 60)} h · ${t("c_week", fmt.hours(c.week / 60) + " h")}`]].map(([k, x]) => html`<div class="row small"><span class="grow">${t(k)}</span><span class="num">${x}</span></div>`)}</section>
      ${topList("agents", t("c_agents"), c.agents, played)}${topList("maps", t("c_maps"), c.maps, played)}
      ${topList("weapons", t("c_weapons"), c.weapons, w => html`<div class="row" data-key="w${w.name}${w.kind}">${w.image ? html`<img class="cover" style="background:none;object-fit:contain" src="${w.image}" alt="" loading="lazy">` : html`<span class="frame cover"></span>`}<b class="grow clip">${meansName(w)}</b><span class="num">${t("c_kills", w.kills)}</span></div>`)}
      <div class="muted small">${t("c_from", c.games)} ${new Date(c.since).toLocaleDateString(lang())}</div>`}
    ${c && c.matches.length > 0 && html`<section class="stack"><h2>${t("v_matches")}</h2><div class="card flush list">${c.matches.slice(0, ui.valMatches).map(matchRow)}</div>
      ${c.matches.length > ui.valMatches ? html`<button class="btn wide" data-act="valMatches">${t("show_more", Math.min(15, c.matches.length - ui.valMatches))}</button>` : html`<button class="btn wide" data-act="valOlder" ${raw(ui.older ? "disabled" : "")}>${t(ui.older ? "loading" : "c_older")}</button>`}
      ${c.matches.some(m => m.partial) && html`<div class="muted small">${t("v_partial")}</div>`}</section>`}
    ${v.mail.length > 0 && html`<button class="btn wide" data-act="mail">${icon("mail", "sm")}${t("m_title")} · ${v.mail.length}</button>`}
    <section class="stack"><h2>${t("p_title")}</h2>${v.penalties.length ? v.penalties.map(penaltyCard) : html`<div class="card row">${icon("check")}<span class="grow">${t("p_none")}</span></div>`}
      ${v.served.length > 0 && html`<div class="muted small">${t("p_served")}</div><div class="card flush list">${v.served.map(p => html`<div class="row" data-key="s${p.id}"><span class="grow"><b class="clip2">${penaltyName(p)}</b><span class="muted small clip">${p.why}</span></span><span class="muted small num">${p.ends > 0 ? t("p_over", fmt.date(p.ends)) : ""}</span></div>`)}</div>`}</section>`;
}
const clock = seconds => `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
/** Who queued together has the same color. */
const partyDot = p => p.party > 0 ? html`<i class="party" ${raw(`style="background:hsl(${(p.party * 67) % 360} 75% 60%)"`)}></i>` : "";
const who = p => p ? html`<span class="whom ${p.mine ? "ours" : "theirs"}"><img src="${p.agentImage}" alt=""><span class="clip">${p.me ? t("you") : p.name || p.agent}</span></span>` : "";
/** One round: how it went, the money, and what happened where. */
function valRound(m, people) {
  const n = Math.min(ui.round, m.play.length - 1), r = m.play[n], step = Math.min(ui.step, r.events.length - 1), e = r.events[step], pos = ([x, y]) => raw(`style="left:${(+x * 100).toFixed(1)}%;top:${(+y * 100).toFixed(1)}%"`);
  const doer = e && people[[e.killer, e.planter, e.defuser].find(i => i >= 0)];
  return html`<div class="rounds pick line">${m.play.map((x, i) => html`<button class="${x.won ? "on" : ""} ${i === n ? "now" : ""}" data-act="round" data-arg="${i}" aria-label="${t("c_round_n", i + 1)}">${i + 1}</button>`)}</div>
    <section class="card stack"><div class="row"><h2 class="grow">${t("c_round_n", r.n)}</h2><b class="${r.won ? "good" : "bad"}">${t(r.won ? "c_won" : "c_lost")}</b></div>
      <div class="muted small">${[t("h_" + (TEXT["h_" + r.how] ? r.how : "time")), r.site && t("c_site", r.site), TEXT["x9_" + r.special] && t("x9_" + r.special)].filter(Boolean).join(" · ")}</div>
      <div class="list small"><div class="row"><span class="grow">${t("c_team_value")}</span><span class="num"><b class="ours">${fmt.number(r.value[0])}</b> × <b class="theirs">${fmt.number(r.value[1])}</b></span></div>
        <div class="row"><span class="grow">${t("c_yours")}</span><span class="num clip">${[r.mine.weapon, fmt.number(r.mine.value)].filter(Boolean).join(" · ")}</span></div><div class="row"><span class="grow">${t("c_spent")}</span><span class="num">${fmt.number(r.mine.spent)} · ${t("c_left", fmt.number(r.mine.left))}</span></div>
        <div class="row"><span class="grow">${t("c_did")}</span><span class="num">${t("c_kills", r.mine.kills)} · ${t("c_damage", r.mine.damage)}${r.mine.died ? "" : ` · ${t("c_survived")}`}</span></div></div></section>
    ${e && m.mini && html`<section class="card stack"><div class="minimap"><img src="${m.mini}" alt="${m.map}">${r.events.slice(0, step).filter(x => x.victim >= 0 && x.at).map(x => html`<i class="fell ${people[x.victim].mine ? "ours" : "theirs"}" data-key="f${x.victim}" ${pos(x.at)}>×</i>`)}
        ${e.people.map(([i, x, y]) => people[i] && html`<i class="dot ${people[i].mine ? "ours" : "theirs"} ${people[i].me ? "me" : ""}" data-key="d${i}" ${pos([x, y])}><img src="${people[i].agentImage}" alt="${people[i].agent}"></i>`)}
        ${e.at && html`<i class="hit" data-key="hit" ${pos(e.at)}></i>`}</div>
      <div class="row"><button class="btn slim" data-act="step" data-arg="-1" aria-label="${t("c_before")}" ${raw(step ? "" : "disabled")}>${icon("back", "sm")}</button><button class="btn primary grow" data-act="playRound">${icon(ui.playing ? "pause" : "play", "sm")}${t(ui.playing ? "c_stop" : "c_play")}</button><button class="btn slim" data-act="step" data-arg="1" aria-label="${t("c_after")}" ${raw(step < r.events.length - 1 ? "" : "disabled")}>${icon("chevron", "sm")}</button></div></section>`}
    <section class="card flush list">${r.events.map((x, i) => html`<button class="row small event ${i === step ? "on" : ""}" style="width:100%" data-act="toStep" data-arg="${i}"><span class="muted num">${clock(x.t)}</span>${x.victim >= 0 ? html`${who(people[x.killer])}<span class="muted grow clip" style="text-align:center">${meansName(x.with)}</span>${who(people[x.victim])}` : html`${who(people[x.planter >= 0 ? x.planter : x.defuser])}<span class="grow">${t(x.planter >= 0 ? "c_planted" : "c_defused")}</span>`}</button>`)}</section>`;
}
function valMatch() {
  const m = ui.match, back = html`<div class="row"><button class="icon-btn" data-act="closeMatch" aria-label="${t("v_matches")}">${icon("back")}</button><h2 class="grow clip">${m.map || t("loading")}</h2>${m.teams && shareButton("match")}</div>`;
  if (m.error) return html`${back}${empty("alert", m.error)}`;
  if (!m.teams) return html`${back}${empty("refresh", t("loading"))}`;
  const people = []; m.teams.forEach(team => team.players.forEach(p => { people[p.i] = p; }));
  const tabs = [["board", t("c_board")], ...m.play.length ? [["rounds", t("c_rounds")]] : [], ["duels", t("c_duels")]];
  return html`${back}<section class="card stack"><div class="muted small">${queue(m.queue)} · ${fmt.date(m.start)} · ${fmt.minutes(m.minutes)}</div>${m.rounds.length > 0 && html`<div class="rounds">${m.rounds.map(x => html`<i class="${x ? "on" : ""}"></i>`)}</div>`}</section>
    ${seg("matchTab", ui.matchTab, tabs)}
    ${ui.matchTab === "rounds" && m.play.length ? valRound(m, people) : ui.matchTab === "duels" ? html`<section class="card flush list">${m.duels.map(d => { const p = people[d.i], all = d.kills + d.deaths; return html`<div class="row" data-key="u${d.i}">${img(p.agentImage, "thumb")}<span class="grow"><b class="clip">${p.name || p.agent}</b>${bar(all ? d.kills / all : 0)}</span><b class="num ${d.kills > d.deaths ? "good" : d.kills < d.deaths ? "bad" : ""}">${d.kills}–${d.deaths}</b></div>`; })}</section><div class="muted small">${t("c_duels_hint")}</div>`
    : html`${m.teams.map(team => html`<section class="card stack"><div class="row"><h2 class="grow">${t(m.teams.length === 1 ? "v_players" : team.mine ? "v_us" : "v_them")}</h2>${m.teams.length > 1 && html`<b class="num ${team.won ? "good" : "bad"}">${team.rounds}</b>`}</div>
      <div class="score muted small"><span></span><span></span><span class="r">ACS</span><span class="r">K/D/A</span><span class="r">HS</span></div>
      ${team.players.map(p => html`<div class="score num"><img src="${p.agentImage}" alt="${p.agent}">${p.id ? html`<button class="clip" data-act="profile" data-arg="${p.id}">${partyDot(p)}${p.name}</button>` : html`<span class="clip ${p.me ? "me" : ""}">${partyDot(p)}${p.name || p.agent}</span>`}<b class="r">${p.score}</b><span class="r">${p.kills}/${p.deaths}/${p.assists}</span><span class="r muted">${p.headshots}%</span></div>`)}</section>`)}
    <div class="muted small">${people.some(p => p && p.party) ? `${t("c_party_hint")} ` : ""}${t("v_hidden")}</div>`}`;
}
function valPass() {
  const p = S.valorant.pass, pace = p && p.pace, open = { xp: p ? p.missions.filter(m => !m.complete).reduce((n, m) => n + m.xp, 0) : 0 };
  if (!p) return empty("star", t(S.valorant.busy.includes("pass") ? "loading" : "shop_error"));
  return html`${p.name && html`<section class="card now stack"><div class="row"><div class="grow"><h2 class="clip">${p.name}</h2><div class="muted small">${t("ends", fmt.date(p.ends))}</div></div><b class="num" style="font-size:22px">${p.level}/${p.levels}</b></div>${bar(p.levels ? p.level / p.levels : 0)}
      ${p.need > 0 && html`<div class="muted small num">${t("v_next_level", `${fmt.number(p.xp)}/${fmt.number(p.need)}`)}</div>`}
      ${p.next.length > 0 && html`<div class="list">${p.next.map((x, i) => html`<div class="row">${x.image ? html`<img class="thumb" style="object-fit:contain" src="${x.image}" alt="" loading="lazy">` : html`<span class="frame thumb"></span>`}<span class="grow clip2 small">${x.name}</span><span class="muted small num">${p.level + i + 1}</span></div>`)}</div>`}</section>`}
    ${pace && html`<section class="card stack">${pace.left ? html`<div class="row"><h2 class="grow">${t("v_pace")}</h2><b class="num">${t("v_pace_day", fmt.number(pace.perDay))}</b></div>
        <div class="muted small">${t("v_pace_left", fmt.number(pace.left))} · ${t("v_pace_days", pace.days)}${pace.goal === p.levels ? "" : ` · ${t("v_pace_goal", pace.goal)}`}</div>
        <div class="small ${pace.reach >= pace.goal ? "good" : ""}">${t("v_pace_now", fmt.number(pace.average))}: ${pace.reach >= pace.goal ? t("v_pace_ok") : t("v_pace_slow", pace.reach)}</div>
        ${open.xp > 0 && html`<div class="muted small">${t("v_pace_missions", fmt.number(open.xp))}</div>`}` : html`<div class="row"><span class="tick on">${icon("check", "sm")}</span><b>${t("v_pace_done")}</b></div>`}</section>`}
    ${p.events.map(e => html`<section class="card stack" data-key="e${e.name}"><div class="row"><div class="grow"><h2 class="clip">${e.name}</h2><div class="muted small">${t("ends", fmt.date(e.ends))}</div></div><b class="num">${e.level}/${e.levels}</b></div>${bar(e.levels ? e.level / e.levels : 0)}${e.next.length > 0 && html`<div class="list">${e.next.map(x => html`<div class="row small">${x.image ? html`<img class="thumb" style="object-fit:contain" src="${x.image}" alt="" loading="lazy">` : html`<span class="frame thumb"></span>`}<span class="grow clip2">${x.name}</span></div>`)}</div>`}</section>`)}
    ${p.missions.length > 0 ? html`<section class="stack"><h2>${t("v_missions")}</h2><div class="card flush list">${p.missions.map(m => html`<div class="stack tight"><div class="row"><span class="grow">${m.title}</span><span class="tick ${m.complete ? "on" : ""}">${icon("check", "sm")}</span></div>${bar(m.goal ? Math.min(1, m.done / m.goal) : 0, m.complete ? "done" : "")}<div class="row muted small num"><span class="grow">${fmt.number(m.done)}/${fmt.number(m.goal)}</span><span>${fmt.number(m.xp)} XP</span></div></div>`)}</div></section>` : empty("check", t("v_no_missions"))}`;
}
// ---------------------------------------------------------------- Valorant: what is worn

const gunOf = id => S.valorant.loadout.guns.find(g => g.id === id);
/** One number or switch of the crosshair being made. */
const aimSlider = (section, key, label, min, max, step) => { const x = Aim.get(ui.aim, section, key); return html`<label class="stack tight" data-key="a${section}${key}"><span class="row small"><span class="grow">${label}</span><b class="num">${x}</b></span><input type="range" min="${min}" max="${max}" step="${step}" value="${x}" data-aim="${section}|${key}" aria-label="${label}"></label>`; };
const aimSwitch = (section, key, label) => setting(label, "", toggle(Aim.get(ui.aim, section, key), "aimSet", label, `${section}|${key}`));
function aimLines(section, n) {
  const on = Aim.get(ui.aim, section, n + "b");
  return html`<section class="card stack">${aimSwitch(section, n + "b", t(n ? "a_outer" : "a_inner"))}${on ? html`${aimSlider(section, n + "l", t("a_length"), 0, 20, 1)}${aimSwitch(section, n + "g", t("a_split"))}${Aim.get(ui.aim, section, n + "g") ? aimSlider(section, n + "v", t("a_vertical"), 0, 20, 1) : ""}${aimSlider(section, n + "t", t("a_thickness"), 0, 10, 1)}
      ${aimSlider(section, n + "o", t("a_offset"), 0, n ? 40 : 20, 1)}${aimSlider(section, n + "a", t("a_opacity"), 0, 1, 0.05)}${aimSwitch(section, n + "m", t("a_moving"))}${aimSwitch(section, n + "f", t("a_firing"))}` : ""}</section>`;
}
/** Making a crosshair: the game takes its code, so this works without touching the account. */
/** Keeps what is being made: Android closes the app without asking. */
let draftTimer = 0;
function keepDraft() {
  const aim = ui.aim, now = aim && { name: "", code: Aim.code(aim), outline: aim.k.P || "", ads: aim.k.A || "" };
  if (!now || JSON.stringify(now) === JSON.stringify(S.settings.crosshairDraft)) return;
  clearTimeout(draftTimer); draftTimer = setTimeout(() => set({ crosshairDraft: now }), 700);
}
/** A kept crosshair: its code, plus the outline colors the code can't carry. */
const aimOf = x => { const aim = Aim.parse(x.code); if (aim) for (const [k, v] of [["P", x.outline], ["A", x.ads]]) if (v) aim.k[k] = v; return aim; };
/** Sent with the game open: the app keeps it there until the game closes. */
const aimWaitCard = short => html`<div class="card stack now"><div class="row">${icon("refresh", "sm")}<b class="grow clip">${t("a_wait", S.valorant.aimWait.name)}</b><button class="btn slim" data-act="aimStop">${t("a_wait_stop")}</button></div><div class="small">${t(short ? "a_wait_short" : "a_wait_what")}</div>${!short && S.valorant.aimWait.again > 0 && html`<div class="muted small">${t("a_wait_again", S.valorant.aimWait.again)}</div>`}</div>`;
/** The crosshairs in the game, and where this one goes. */
function aimGameSheet() {
  const g = ui.aimGame, close = html`<button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button>`, head = html`<div class="row"><div class="grow"><h2>${t("a_send")}</h2><div class="muted small clip">${S.valorant.name}#${S.valorant.tag}</div></div>${close}</div>`;
  if (!S.settings.valorant.aim) return html`<div role="dialog" aria-label="${t("a_send")}">${head}<div class="scroll stack"><p>${t("a_allow_what")}</p><div class="note">${icon("alert", "sm")}<div>${t("a_allow_risk")}</div></div></div><button class="btn primary wide" data-act="aimAllow">${t("a_allow")}</button></div>`;
  if (g.error) return html`<div role="dialog" aria-label="${t("a_send")}">${head}${empty("alert", g.error)}<button class="btn wide" data-act="aimGame">${t("a_again")}</button></div>`;
  if (!g.list) return html`<div role="dialog" aria-label="${t("a_send")}">${head}${empty("refresh", t("loading"))}</div>`;
  const row = (x, i) => html`<button class="row aim-row ${g.at === i ? "on" : ""}" style="width:100%" data-key="g${i}" data-act="aimPlace" data-arg="${i}" aria-pressed="${g.at === i}"><span class="aims one"><span class="dark">${Aim.picture(Aim.from(x), "P", 2.4)}</span></span><span class="grow"><b class="clip">${x.name || t("v_none")}</b>${i === g.current && html`<span class="muted small">${t("a_using")}</span>`}</span>${g.at === i && icon("check", "sm")}</button>`;
  return html`<div role="dialog" aria-label="${t("a_send")}">${head}<div class="muted small">${t(g.room ? "a_where" : "a_full")}</div>
    <div class="scroll stack">${S.valorant.aimWait ? aimWaitCard(true) : g.lost && html`<div class="note">${icon("alert", "sm")}<div>${t("a_lost")}</div></div>`}<div class="list">${g.room && html`<button class="row aim-row ${g.at === -1 ? "on" : ""}" style="width:100%" data-act="aimPlace" data-arg="-1" aria-pressed="${g.at === -1}"><span class="aims one"><span class="dark">${Aim.picture(ui.aim, "P", 2.4)}</span></span><b class="grow">${t("a_new")}</b>${g.at === -1 && icon("check", "sm")}</button>`}${g.list.map(row)}</div>${!S.valorant.aimWait && html`<div class="muted small">${t("a_send_note")}</div>`}${g.last && html`<button class="row small muted" style="width:100%" data-act="aimGame"><span class="grow">${t("a_last_" + g.last)}${g.saved > 0 && ` · ${fmt.date(g.saved)}`}</span>${icon("refresh", "sm")}</button>`}</div>
    <form class="stack" data-submit="aimSend"><label class="stack tight"><span class="small">${t("name")}</span><input class="field" name="label" maxlength="100" value="${g.name}" autocomplete="off" data-keep data-key="n${g.at}"></label>
      <button class="btn primary wide" ${raw(g.busy || g.at === null ? "disabled" : "")}>${g.busy ? `${t("a_sending")}…` : g.at === null ? t("a_choose") : g.at < 0 ? t("a_add") : t("a_replace", g.list[g.at].name || t("v_none"))}</button></form>
    ${g.at !== null && g.at >= 0 && g.at !== g.current && html`<button class="btn wide" data-act="aimWear" data-arg="${g.at}" ${raw(g.busy ? "disabled" : "")}>${icon("check", "sm")}${t("a_wear")}</button>`}<div class="chips line">${g.at !== null && g.at >= 0 ? html`<button class="chip" data-act="aimEdit" data-arg="${g.at}">${t("a_edit")}</button>` : ""}${g.undo && html`<button class="chip" data-act="aimUndo" ${raw(g.busy ? "disabled" : "")}>${t("a_undo")}</button>`}</div>
    </div>`;
}
function valAim() {
  keepDraft();
  const aim = ui.aim, at = ui.aimAt, code = Aim.code(aim), saved = S.settings.crosshairs || [], line = Aim.outline(aim, at), two = ["P", "A"].some(x => Aim.outline(aim, x) !== "#000000"), custom = Aim.get(aim, at, "c") === 8, own = at !== "A" || !Aim.get(aim, "", "p");
  return html`<div class="row"><button class="icon-btn" data-act="closeAim" aria-label="${t("back")}">${icon("back")}</button><h2 class="grow">${t("a_title")}</h2></div>
    <div class="aims stay">${["sky", "wall", "dark"].map(x => html`<span class="${x}">${Aim.picture(aim, at)}</span>`)}</div>
    ${S.valorant.aimWait && aimWaitCard()}<button class="btn primary wide" data-act="aimGame">${icon("play", "sm")}${t("a_send")}</button>
    <section class="card stack"><code class="small">${code}</code><div class="pair"><button class="btn" data-act="aimCopy">${t("a_copy")}</button><button class="btn" data-act="sheet" data-arg="aim">${t("a_paste")}</button></div><div class="muted small">${t(two ? "a_how_two" : "a_how")}</div></section>
    <div class="chips line">${saved.map((x, i) => { const a = aimOf(x); return a && html`<button class="chip aim ${Aim.same(a, aim) ? "on" : ""}" data-act="aimLoad" data-arg="${i}">${Aim.picture(a, "P", 2.4)}<span class="clip">${x.name}</span></button>`; })}<button class="chip" data-act="sheet" data-arg="aimSave">${icon("plus", "sm")}${t("save")}</button></div>
    ${seg("aimAt", at, [["P", t("a_main")], ["A", t("a_ads")], ["S", t("a_sniper")]])}
    ${at !== "P" && html`<section class="card">${at === "A" ? setting(t("a_same"), "", toggle(Aim.get(aim, "", "p"), "aimSame", t("a_same"))) : aimSwitch("S", "d", t("a_dot"))}</section>`}
    ${own && html`<section class="card stack"><b>${t("a_color")}</b><div class="looks wrap">${Aim.COLORS.map((c, i) => html`<button class="${Aim.get(aim, at, "c") === i ? "on" : ""}" data-act="aimColor" data-arg="${i}" aria-label="#${c}" ${raw(`style="background:#${c}"`)}></button>`)}<label class="own ${custom ? "on" : ""}" aria-label="${t("a_custom")}"><input type="color" value="${Aim.color(aim, at).toLowerCase()}" data-aim="${at}|${Aim.TEXT_KEYS[at]}"></label></div>
      ${at === "S" ? html`${aimSlider("S", "s", t("a_size"), 0, 4, 0.1)}${aimSlider("S", "o", t("a_opacity"), 0, 1, 0.05)}` : ""}</section>
    ${at !== "S" && html`<section class="card stack">${aimSwitch(at, "h", t("a_outline"))}${Aim.get(aim, at, "h") ? html`<div class="looks wrap">${["000000", ...Aim.COLORS].map(c => html`<button class="${line === "#" + c ? "on" : ""}" data-act="aimLine" data-arg="${c}" aria-label="${t("a_outline")} #${c}" ${raw(`style="background:#${c}"`)}></button>`)}<label class="own ${["000000", ...Aim.COLORS].includes(line.slice(1)) ? "" : "on"}" aria-label="${t("a_outline")}: ${t("a_custom")}"><input type="color" value="${line.toLowerCase()}" data-aim="k|${at}"></label></div>${aimSlider(at, "t", t("a_thickness"), 1, 6, 1)}${aimSlider(at, "o", t("a_opacity"), 0, 1, 0.05)}` : ""}</section>
      <section class="card stack">${aimSwitch(at, "d", t("a_dot"))}${Aim.get(aim, at, "d") ? html`${aimSlider(at, "z", t("a_size"), 1, 6, 1)}${aimSlider(at, "a", t("a_opacity"), 0, 1, 0.05)}` : ""}</section>${aimLines(at, 0)}${aimLines(at, 1)}`}`}`;
}
function valGear() {
  if (ui.aim) return valAim();
  const v = S.valorant, l = v.loadout;
  if (!l) return empty("list", t(v.busy.includes("gear") || v.busy.includes("profile") ? "loading" : "shop_error"));
  const place = (label, x, arg) => html`<button class="row" style="width:100%" data-act="gear" data-arg="${arg}">${x.image && img(x.image, "thumb")}<span class="grow"><span class="muted small">${label}</span><b class="clip">${x.name || t("v_none")}</b></span>${icon("chevron", "sm")}</button>`;
  return html`<section class="stack"><div class="row"><h2 class="grow">${t("v_presets")}</h2>${shareButton("gear")}${l.canUndo && html`<button class="btn slim" data-act="gearUndo">${t("undo")}</button>`}</div>
      <div class="chips line">${l.presets.map(p => html`<button class="chip ${p.on ? "on" : ""}" data-act="preset" data-arg="${p.id}"><span class="clip">${p.name}</span></button>`)}<button class="chip" data-act="preset">${icon("plus", "sm")}${t("v_preset_new")}</button></div>
      <button class="btn wide" data-act="shuffleSheet">${icon("refresh", "sm")}${t("v_shuffle")}</button></section>
    <section class="card flush list">${place(t("v_card"), l.card, "card")}${place(t("v_title"), l.title, "title")}<button class="row" style="width:100%" data-act="aim"><span class="aims one"><span class="dark">${Aim.picture(aimOf((S.settings.crosshairs || [])[0] || {}) || Aim.parse("0;P;c;5;0l;4;0o;2;0a;1;0f;0;1b;0"), "P", 2.4)}</span></span><span class="grow"><b>${t("a_title")}</b><span class="muted small">${t("a_pitch")}</span></span>${icon("chevron", "sm")}</button></section>
    <section class="stack"><h2>${t("v_wheel")}</h2><div class="wheel">${l.wheel.map((x, i) => html`<button data-act="gear" data-arg="expression|${i}" aria-label="${t("v_wheel")} ${i + 1}: ${x.name}">${x.image && html`<img src="${x.image}" alt="" loading="lazy">`}</button>`)}</div></section>
    ${[...new Set(l.guns.map(g => g.kind))].map(kind => html`<section class="stack" data-key="k${kind}"><h2>${TEXT["g_" + kind] ? t("g_" + kind) : kind}</h2><div class="skins">${l.guns.filter(g => g.kind === kind).map(g => html`<button class="skin" ${tierStyle(g.tier)} data-key="g${g.id}" data-act="gear" data-arg="${g.id}">
      ${g.buddy && g.buddy.image && html`<img class="charm" src="${g.buddy.image}" alt="${g.buddy.name}" loading="lazy">`}<img src="${g.image}" alt="" loading="lazy"><b class="clip2 small">${g.name}</b>${!g.name.includes(g.weapon) && html`<span class="muted small">${g.weapon}</span>`}</button>`)}</div></section>`)}
    <div class="muted small">${t("v_gear_note")}</div>`;
}
/** What the open sheet would change; null while it is what is already worn. */
function gearChange() {
  const g = ui.gear, l = S.valorant.loadout;
  if (g.place === "card" || g.place === "title") return g.pick && g.pick !== l[g.place].id ? { [g.place]: g.pick } : null;
  if (g.place === "expression") return g.pick && g.pick !== l.wheel[g.slot].id ? { slot: g.slot, item: g.pick } : null;
  const now = gunOf(g.place), look = g.skin !== now.skin || g.level !== now.level || g.chroma !== now.chroma, buddy = g.buddy !== (now.buddy ? now.buddy.id : "");
  return look || buddy ? { weapon: g.place, ...look && { skin: g.skin, level: g.level, chroma: g.chroma }, ...buddy && { buddy: g.buddy } } : null;
}
/** Something to wear; what the account lacks can only be wished for. */
const mini = (x, on, act, extra = "") => html`<button class="mini ${on ? "on" : ""} ${x.own === false ? "lacks" : ""}" ${x.tier ? tierStyle(x.tier) : ""} data-key="i${x.id}" data-act="${x.own === false ? "wish" : act}" data-arg="${x.id}" aria-pressed="${x.own === false ? S.valorant.wishlist.includes(x.id) : !!on}">${x.own === false && html`<span class="heart ${S.valorant.wishlist.includes(x.id) ? "on" : ""}">${icon("heart", "sm")}</span>`}${x.image ? html`<img src="${on && x.moving || x.image}" alt="" loading="lazy">` : ""}<span class="clip2">${x.name || t("v_none")}</span>${extra}</button>`;
function gearSheet() {
  const g = ui.gear, gun = g.slot === undefined && g.place !== "card" && g.place !== "title" && gunOf(g.place), q = ui.sheetQuery.trim().toLowerCase();
  const title = gun ? g.buddies ? t("v_buddy") : gun.weapon : t({ card: "v_card", title: "v_title" }[g.place] || "v_wheel");
  const head = html`<div class="row">${g.buddies && html`<button class="icon-btn" data-act="gearBuddies" aria-label="${t("back")}">${icon("back")}</button>`}<h2 class="grow clip">${title}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>`;
  const list = g.buddies ? g.buddyList : g.list, button = html`<button class="btn primary wide" data-act="equip" ${raw(g.busy || !gearChange() ? "disabled" : "")}>${g.busy ? `${t("equipping")}…` : t(gearChange() ? "equip" : "equipped")}</button>`;
  if (!list) return html`<div role="dialog" aria-label="${title}">${head}${empty("refresh", t("loading"))}</div>`;
  const search = html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search")}" value="${ui.sheetQuery}" data-input="sheetQuery" data-keep></div>`, lacks = html`<button class="btn wide" data-act="gearAll" ${raw(g.asking ? "disabled" : "")}>${t(g.asking ? "loading" : g.all ? "v_only_mine" : "v_all_too")}</button>`;
  const found = list.filter(x => !q || x.name.toLowerCase().includes(q)), grid = (act, pick, extra) => found.length ? html`<div class="minis ${g.place === "title" ? "names" : ""}">${found.map(x => mini(x, x.id === pick, act, extra && extra(x)))}</div>` : empty("search", t("no_match"));
  if (g.buddies) return html`<div role="dialog" aria-label="${title}">${head}${search}<div class="scroll">${grid("gearBuddy", g.buddy, x => x.free < x.copies ? html`<span class="muted small num">${x.free ? t("v_copies", `${x.free}/${x.copies}`) : t("v_in_use")}</span>` : "")}${lacks}</div></div>`;
  if (!gun) return html`<div role="dialog" aria-label="${title}">${head}${search}<div class="scroll">${grid("gearPick", g.pick)}${lacks}</div>${button}</div>`;
  const skin = list.find(x => x.id === g.skin), chroma = skin && skin.chromas.find(c => c.id === g.chroma), buddy = g.buddy && ((g.buddyList || []).find(x => x.id === g.buddy) || gun.buddy);
  return html`<div role="dialog" aria-label="${title}">${head}<img class="worn" src="${chroma && chroma.image || (skin || gun).image}" alt=""><div class="small"><b class="clip">${skin ? skin.name : gun.name}</b></div>
    ${skin && skin.chromas.length > 1 && html`<div class="looks">${skin.chromas.map((c, i) => html`<button class="${c.id === g.chroma ? "on" : ""}" data-act="gearChroma" data-arg="${c.id}" aria-label="${c.name.replace(/\s+/g, " ")}" ${raw(c.own ? "" : "disabled")}><img src="${c.swatch || c.image}" alt="" style="object-fit:${c.swatch ? "cover" : "contain"}"></button>`)}</div>`}
    ${skin && skin.levels.length > 1 && html`<div class="chips line">${skin.levels.map((l, i) => html`<button class="chip ${l.id === g.level ? "on" : ""}" data-act="gearLevel" data-arg="${l.id}" ${raw(l.own ? "" : "disabled")}>${i + 1}${l.kind && ` · ${TEXT["l_" + l.kind] ? t("l_" + l.kind) : l.kind}`}</button>`)}</div>`}
    <div class="scroll"><div class="minis">${list.map(x => mini(x, x.id === g.skin, "gearSkin"))}</div>${lacks}</div>
    ${gun.kind !== "Melee" && html`<div class="row"><button class="row grow" data-act="gearBuddies">${img(buddy && buddy.image, "thumb fit")}<span class="grow"><span class="muted small">${t("v_buddy")}</span><b class="clip">${buddy ? buddy.name : t("v_none")}</b></span></button>${g.buddy ? html`<button class="btn slim" data-act="gearBuddy" data-arg="">${t("remove")}</button>` : icon("chevron", "sm")}</div>`}
    ${button}</div>`;
}
/** Shuffles everything, or only among some rarities. */
function shuffleSheet() {
  const v = S.valorant, have = Object.entries(v.tiers).filter(([id]) => v.tiersOwned.includes(id)).sort((a, b) => a[1].rank - b[1].rank);
  return html`<div role="dialog" aria-label="${t("v_shuffle")}"><div class="row"><h2 class="grow">${t("v_shuffle")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div><div class="muted small">${t("v_shuffle_hint")}</div>
    <div class="chips"><button class="chip ${ui.shuffle.size ? "" : "on"}" aria-pressed="${!ui.shuffle.size}" data-act="shuffleTier" data-arg="">${t("all")}</button>${have.map(([id, x]) => html`<button class="chip ${ui.shuffle.has(id) ? "on" : ""}" aria-pressed="${ui.shuffle.has(id)}" data-act="shuffleTier" data-arg="${id}">${x.icon && html`<img class="tier" src="${x.icon}" alt="">`}${x.name}</button>`)}</div>
    <button class="btn primary wide" data-act="gearShuffle" ${raw(ui.dressing ? "disabled" : "")}>${ui.dressing ? `${t("equipping")}…` : t("v_shuffle_do")}</button></div>`;
}
function presetSheet() {
  const p = S.valorant.loadout.presets.find(x => x.id === ui.preset);
  return html`<div role="dialog" aria-label="${t("v_presets")}"><div class="row"><h2 class="grow clip">${p ? p.name : t("v_preset_new")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>
    ${p ? html`<button class="btn primary wide" data-act="usePreset" ${raw(p.on || ui.dressing ? "disabled" : "")}>${ui.dressing ? `${t("equipping")}…` : t(p.on ? "equipped" : "equip")}</button>` : html`<div class="muted small">${t("v_preset_hint")}</div>`}
    <form class="stack" data-submit="savePreset"><label class="stack tight"><span>${t("name")}</span><input class="field" name="label" maxlength="24" value="${p ? p.name : ""}" autocomplete="off" data-keep></label><button class="btn wide ${p ? "" : "primary"}">${t("save")}</button></form>
    ${p && html`${!p.on && html`<button class="btn wide" data-act="replacePreset">${t("v_preset_replace")}</button>`}<button class="btn wide danger" data-act="deletePreset">${t("delete")}</button>`}</div>`;
}
/** Everything of the game of each kind: asked once per language, there are thousands. */
const skinLists = {}, KINDS = ["skin", "buddy", "spray", "card", "title", "flex"], GUIDE = ["agent", "gun", "map", "rank"];
function valSkins() {
  const v = S.valorant, kind = ui.valKind, place = `${here} ${kind}`, key = lang() + v.owned.length, mine = skinLists[place] || (skinLists[place] = { key: "", skins: null });
  if (mine.key !== key) { mine.key = key; (kind === "skin" ? engine.call("valorant.skins") : GUIDE.includes(kind) ? engine.call("valorant.guide").then(x => x[kind]) : engine.call("valorant.things", { kind })).then(x => { mine.skins = x; render(); }).catch(e => { mine.key = ""; failed(e.message); }); }
  const allSkins = mine.skins;
  const kinds = html`<div class="chips line">${[...KINDS, ...GUIDE].map(k => html`<button class="chip ${k === kind ? "on" : ""}" aria-pressed="${k === kind}" data-act="valKind" data-arg="${k}">${t("k_" + k)}</button>`)}</div>`;
  if (GUIDE.includes(kind)) return html`${kinds}${valGuide(kind, allSkins)}`;
  if (kind !== "skin") return html`${kinds}${valThings(allSkins || [], !allSkins)}`;
  const owned = new Set(v.owned), wished = new Set(v.wishlist), q = ui.query.trim().toLowerCase();
  const weapons = allSkins ? [...new Set(allSkins.map(x => x.weapon))].sort((a, b) => a.localeCompare(b)) : [];
  const list = (allSkins || []).filter(x => (ui.valOnly !== "owned" || owned.has(x.id)) && (ui.valOnly !== "wished" || wished.has(x.id)) && (!ui.valWeapon || x.weapon === ui.valWeapon) && (!q || x.name.toLowerCase().includes(q)));
  const worth = {}; if (ui.valOnly === "owned") for (const x of list) worth[x.weapon] = (worth[x.weapon] || 0) + x.price;
  return html`${kinds}<section class="card stats num">${[[fmt.number(owned.size), "v_owned"], [fmt.number(wished.size), "v_wished"], [html`≈ ${fmt.number(v.value)}`, "v_value"]].map(([x, k]) => html`<div><b style="font-size:18px">${x}</b><span class="muted small">${t(k)}</span></div>`)}</section>
    <div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("v_search")}" value="${ui.query}" data-input="query" data-keep></div>
    <div class="chips line">${[["", t("all")], ["owned", t("v_owned")], ["wished", t("v_wished")]].map(([id, name]) => html`<button class="chip ${ui.valOnly === id ? "on" : ""}" aria-pressed="${ui.valOnly === id}" data-act="valOnly" data-arg="${id}">${name}</button>`)}</div>
    <div class="chips line">${weapons.map(w => html`<button class="chip ${ui.valWeapon === w ? "on" : ""}" aria-pressed="${ui.valWeapon === w}" data-act="valWeapon" data-arg="${w}">${w}</button>`)}</div>
    ${Object.keys(worth).length > 1 && html`<section class="card flush list">${Object.entries(worth).sort((a, b) => b[1] - a[1]).map(([w, n]) => html`<div class="row small"><span class="grow">${w}</span><span class="num">≈ ${fmt.number(n)} VP</span></div>`)}</section>`}
    ${!allSkins ? empty("refresh", t("loading")) : list.length ? html`<div class="skins">${list.slice(0, ui.shown).map(x => saleCard({ ...x, kind: "skin", owned: owned.has(x.id), cost: 0, was: 0 }))}</div>` : empty("search", t("no_match"))}
    ${list.length > ui.shown && html`<div data-more></div>`}`;
}
/** Agents, weapons, maps and ranks to read about. */
function valGuide(kind, all) {
  if (!all) return empty("refresh", t("loading"));
  const q = ui.query.trim().toLowerCase(), list = all.filter(x => !q || x.name.toLowerCase().includes(q));
  return html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search")}" value="${ui.query}" data-input="query" data-keep></div>
    ${!list.length ? empty("search", t("no_match")) : kind === "rank" ? html`<div class="minis">${list.map(x => html`<div class="mini" data-key="r${x.id}">${x.image && html`<img src="${x.image}" alt="" loading="lazy">`}<span>${x.name}</span></div>`)}</div>`
    : html`<div class="card flush list">${list.map(x => html`<button class="row" style="width:100%" data-key="g${x.id}" data-act="guide" data-arg="${x.id}">${kind === "agent" ? img(x.image, "thumb") : html`<img class="cover" style="${kind === "gun" ? "object-fit:contain;background:none" : ""}" src="${x.image}" alt="" loading="lazy">`}<span class="grow"><b class="clip">${x.name}</b><span class="muted small clip2">${kind === "gun" ? `${TEXT["g_" + x.kind] ? t("g_" + x.kind) : x.kind}${x.cost ? ` · ${fmt.number(x.cost)}` : ""}` : x.note}</span></span>${icon("chevron", "sm")}</button>`)}</div>`}`;
}
/** Names on a map, moved down where they would cover one another; sizes are parts of the smallest map on a phone. */
function placed(places) {
  const done = [], high = 15 / 320, wide = name => (name.length * 5.2 + 8) / 320;
  for (const [name, x, y] of [...places].sort((a, b) => a[2] - b[2])) {
    let at = +y;
    for (const [other, ox, oy] of done) if (Math.abs(oy - at) < high && Math.abs(ox - x) < (wide(name) + wide(other)) / 2) at = oy + high;
    done.push([name, +x, Math.min(at, .985)]);
    done.sort((a, b) => a[2] - b[2]);
  }
  return done;
}
function guideSheet() {
  const x = ui.guide, line = (k, v) => v != null && v !== "" && html`<div class="row small"><span class="grow">${t(k)}</span><b class="num">${v}</b></div>`;
  return html`<div role="dialog" aria-label="${x.name}"><div class="row"><div class="grow"><h2 class="clip">${x.name}</h2>${x.note && html`<div class="muted small">${x.note}</div>`}</div><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div><div class="scroll stack">
    ${x.text && html`<p class="small">${x.text}</p>`}${x.parts && x.parts.map(p => html`<div class="row top"><img class="ability" src="${p.image}" alt=""><div class="grow"><b>${p.name}</b><div class="muted small">${p.text}</div></div></div>`)}
    ${x.mini && html`<div class="minimap"><img src="${x.mini}" alt="">${placed(x.places).map(([name, px, py]) => html`<i class="place" ${raw(`style="left:${(+px * 100).toFixed(1)}%;top:${(+py * 100).toFixed(1)}%"`)}>${name}</i>`)}</div>`}
    ${x.damage && html`<img src="${x.image}" alt="" class="worn"><div class="card flush list">${line("u_cost", x.cost ? fmt.number(x.cost) : null)}${line("u_rate", x.rate && fmt.number(x.rate))}${line("u_magazine", x.magazine)}${line("u_reload", x.reload && `${fmt.number(x.reload)} s`)}${line("u_wall", TEXT["u_" + x.wall] ? t("u_" + x.wall) : null)}</div>
      ${x.damage.length > 0 && html`<div class="card flush list"><div class="row small muted"><span class="grow">${t("u_damage")}</span><span class="num">${t("u_parts")}</span></div>${x.damage.map(d => html`<div class="row small"><span class="grow num">${d[0]}–${d[1]} m</span><b class="num">${d[2]} · ${d[3]} · ${d[4]}</b></div>`)}</div>`}`}</div></div>`;
}
const onScreen = new Set();
/** The game open on the computer: party, queue, agent select and match. */
const LOUD = ["queue", "select", "match"];
const livePhase = () => { const l = S.valorant.live; return html`${t("e_" + (l.phase || "wait"))}${l.lobby && l.lobby.map && ` · ${l.lobby.map}`}`; };
function valLive() {
  const l = S.valorant.live, s = S.settings.valorant, p = l.party, b = l.lobby;
  onScreen.add("live " + here);
  return html`<div class="row"><button class="icon-btn" data-act="closeLive" aria-label="${t("back")}">${icon("back")}</button><div class="grow"><h2>${t("e_title")}</h2><div class="muted small">${livePhase()}</div></div>${l.score && l.phase === "match" && html`<b class="num">${l.score[0]}–${l.score[1]}</b>`}${l.phase === "queue" && p && p.since > 0 && html`<b class="num" data-since="${p.since}">${fmt.clock(Date.now() - p.since)}</b>`}${l.phase === "select" && b && b.ends > 0 && html`<b class="num">${until(b.ends)}</b>`}</div>
    ${l.problem && html`<div class="card note">${icon("alert", "sm")}<div>${t("shop_error")}</div></div>`}
    ${!l.phase ? empty("refresh", t("loading")) : l.phase === "off" && html`${empty("games", t("e_off_hint"))}`}
    ${b && liveLobby(b)}${p && !b && liveParty(p, l.phase)}
    <section class="stack"><h2>${t("e_maps")}</h2>${S.valorant.loadout && S.valorant.loadout.presets.length ? html`<div class="muted small">${t("e_maps_hint")}</div><div class="card flush list">${S.valorant.mapPresets.map(m => { const on = S.valorant.loadout.presets.find(x => x.id === m.preset); return html`<button class="row" style="width:100%" data-key="q${m.id}" data-act="mapSheet" data-arg="${m.id}"><img class="cover" src="${m.image}" alt="" loading="lazy"><span class="grow"><b class="clip">${m.name}</b><span class="muted small clip">${on ? on.name : t("e_as_is")}</span></span>${icon("chevron", "sm")}</button>`; })}</div>` : html`<div class="muted small">${t("e_maps_none")}</div>`}</section>
    <section class="card flush list">${setting(t("e_follow"), t("e_follow_hint"), toggle(s.live, "set", t("e_follow"), "valorant.live"))}</section>`;
}
const liveFace = (x, i) => html`<div class="row small" data-key="m${i}">${x.face ? html`<img class="face" src="${x.face}" alt="">` : html`<span class="face"></span>`}<span class="grow clip"><b>${x.me ? t("you") : x.name || "…"}</b>${x.owner && html` <span class="muted">${t("e_owner")}</span>`}</span>${x.ready ? icon("check", "sm") : html`<span class="muted small">${t("e_not_ready")}</span>`}${x.rank && html`<img class="face" style="background:none" src="${x.rank}" alt="">`}</div>`;
function liveParty(p, phase) {
  const searching = phase === "queue", off = raw(ui.partyBusy ? "disabled" : "");
  return html`<section class="card stack"><div class="row"><h2 class="grow">${t("e_party", p.members.length)}</h2><b class="small">${queue(p.queue)}</b></div>${p.members.map(liveFace)}
      ${p.waits > 0 && html`<div class="bad small">${t("e_waits", fmt.clock(p.waits * 1000))}</div>`}
      ${p.owner && !searching && p.queues.length > 1 && html`<div class="chips line">${p.queues.map(q => html`<button class="chip ${q === p.queue ? "on" : ""}" aria-pressed="${q === p.queue}" data-act="party" data-arg="queue|${q}" ${off}>${queue(q)}</button>`)}</div>`}
      ${p.owner && html`<button class="btn wide ${searching ? "" : "primary"}" data-act="party" data-arg="search|${String(!searching)}" ${off}>${t(searching ? "e_stop" : "e_start")}</button>`}
      ${p.members.length > 1 && html`<button class="btn wide" data-act="party" data-arg="ready|${String(!p.ready)}" ${off}>${t(p.ready ? "e_unready" : "e_ready")}</button>`}</section>
    <section class="card stack"><h2>${t("e_invite")}</h2>
      <form class="row" data-submit="partyInvite"><input class="field grow" name="label" placeholder="${t("e_name")}" maxlength="40" autocomplete="off" data-keep><button class="btn" ${off}>${t("e_send")}</button></form>
      ${p.code ? html`<div class="row"><b class="grow num">${p.code}</b><button class="btn slim" data-act="partyCopy">${t("a_copy")}</button>${p.owner && html`<button class="btn slim" data-act="party" data-arg="code|false" ${off}>${t("e_code_off")}</button>`}</div>` : p.owner && html`<button class="btn wide" data-act="party" data-arg="code|true" ${off}>${t("e_code")}</button>`}
      ${p.owner && setting(t("e_open"), t("e_open_hint"), toggle(p.open, "partyOpen", t("e_open")))}</section>
    <section class="card stack"><form class="row" data-submit="partyJoin"><input class="field grow" name="label" placeholder="${t("e_join")}" maxlength="12" autocapitalize="characters" autocomplete="off" data-keep><button class="btn" ${off}>${t("e_enter")}</button></form>
      ${p.members.length > 1 && html`<button class="btn wide danger" data-act="party" data-arg="leave|" ${off}>${t("e_leave")}</button>`}</section>`;
}
function liveLobby(b) {
  const who = x => html`<button class="row small ${x.me ? "on" : ""}" style="width:100%" data-key="w${x.key}" data-act="liveWho" data-arg="${x.key}">${x.agentImage ? img(x.agentImage, "face") : html`<span class="face"></span>`}<span class="grow"><b class="clip">${x.mate && html`<i class="party" style="background:var(--good)"></i>`}${x.me ? t("you") : x.name || x.agent || t("r_hidden")}</b><span class="muted small clip">${[x.agent && (x.name || x.me) ? x.agent : "", x.level > 0 && t("v_level", x.level), x.games > 0 && t("v_wins", `${x.wins}/${x.games}`)].filter(Boolean).join(" · ")}</span></span>
      ${x.wished.length > 0 && html`<span class="off">${icon("heart", "sm fill")}</span>`}${x.agent && !x.locked && b.ends > 0 && html`<span class="muted small">${t("e_thinking")}</span>`}<span style="text-align:right">${x.rankIcon ? html`<img class="face" style="background:none" src="${x.rankIcon}" alt="${x.rank}">` : html`<span class="muted small">…</span>`}</span></button>`;
  const team = (title, players) => players.length > 0 && html`<section class="stack"><h2>${title}</h2><div class="card flush list">${players.map(who)}</div></section>`;
  return html`<section class="vcard">${b.mapImage && html`<img src="${b.mapImage}" alt="">`}<div class="row"><div class="grow"><h2>${b.map || "…"}</h2><div class="muted small">${[queue(b.queue), b.server].filter(Boolean).join(" · ")}</div></div>${b.attacks !== null && html`<b class="small">${t(b.attacks ? "e_attack" : "e_defend")}</b>`}</div></section>
    ${team(t("e_allies"), b.players.filter(x => x.ally))}${b.ends > 0 && b.enemies > 0 && html`<div class="muted small">${t("e_enemy_locks", `${b.enemiesLocked}/${b.enemies}`)}</div>`}${team(t("e_enemies"), b.players.filter(x => !x.ally))}`;
}
/** One player of the match: rank and what they are carrying. */
function liveSheet() {
  const b = S.valorant.live.lobby, x = b && b.players.find(p => p.key === ui.liveOf);
  if (!x) return html`<div role="dialog" aria-label="${t("e_title")}">${empty("search", t("no_match"))}<button class="btn wide" data-act="sheet">${t("close")}</button></div>`;
  return html`<div role="dialog" aria-label="${x.name || x.agent}"><div class="row">${x.agentImage && img(x.agentImage, "thumb")}<div class="grow"><h2 class="clip">${x.me ? t("you") : x.name || x.agent || t("r_hidden")}</h2><div class="muted small">${[x.rank && `${x.rank} · ${x.rr} RR`, x.peak && `${t("v_peak")}: ${x.peak}`].filter(Boolean).join(" · ")}</div></div><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>
    ${x.id && html`<button class="btn wide" data-act="liveProfile" data-arg="${x.id}">${t("e_profile")}</button>`}
    <div class="scroll">${x.skins.length ? html`<div class="minis">${x.skins.map((k, i) => html`<div class="mini ${x.wished.includes(k.name) ? "on" : ""}" ${tierStyle(k.tier)} data-key="z${i}"><img src="${k.image}" alt="" loading="lazy"><span class="clip2">${k.name}</span></div>`)}</div>` : html`<div class="muted small">${t("e_no_skins")}</div>`}</div></div>`;
}
function mapSheet() {
  const m = S.valorant.mapPresets.find(x => x.id === ui.mapOf), row = (id, name) => html`<button class="row" style="width:100%" data-act="mapPreset" data-arg="${id}" aria-pressed="${m.preset === id}"><b class="grow clip">${name}</b>${m.preset === id && icon("check", "sm")}</button>`;
  return html`<div role="dialog" aria-label="${m.name}"><div class="row"><h2 class="grow">${m.name}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div><div class="scroll"><div class="list">${row("", t("e_as_is"))}${S.valorant.loadout.presets.map(p => row(p.id, p.name))}</div></div></div>`;
}
const doorway = (act, symbol, title, line, loud) => html`<button class="card row ${loud ? "now" : ""}" data-act="${act}">${icon(symbol)}<span class="grow"><b class="clip">${title}</b><span class="muted small clip2">${line}</span></span></button>`;
/** Riot's friends: who is online, doing what, and the conversations. */
const present = f => !["off", "mobile"].includes(f.state);
const friendLine = f => f.state === "off" ? f.last ? t("f_last", fmt.date(f.last)) : t("f_off") : [TEXT["f_" + f.state] ? t("f_" + f.state) : "", ["queue", "select", "match", "menu"].includes(f.state) && f.queue ? queue(f.queue) : "", f.map, f.state === "match" && f.ours + f.theirs > 0 ? `${f.ours}–${f.theirs}` : "", f.party > 1 ? `${f.party}/${f.most}` : ""].filter(Boolean).join(" · ");
const friendFace = f => html`<span class="who-face ${present(f) ? "on" : ""}">${f.face ? html`<img class="face" src="${f.face}" alt="" loading="lazy">` : html`<span class="face letter">${(f.name || "?")[0]}</span>`}</span>`;
function valFriends() {
  onScreen.add("friends " + here);
  const d = S.valorant.friends, talk = d.talk && d.list.find(f => f.id === d.talk.id);
  if (talk) return valTalk(talk, d.talk.lines);
  const q = ui.query.trim().toLowerCase(), list = d.list.filter(f => !q || `${f.name}#${f.tag} ${f.note}`.toLowerCase().includes(q)), near = list.filter(present), gone = list.filter(f => !present(f));
  const row = f => html`<button class="row" style="width:100%" data-key="f${f.id}" data-act="talk" data-arg="${f.id}">${friendFace(f)}<span class="grow"><b class="clip">${f.name}${f.note && html` <span class="muted small">${f.note}</span>`}</b><span class="muted small clip">${friendLine(f)}</span></span>${f.tell && icon("bell", "sm")}${f.unread > 0 && html`<b class="count num">${f.unread}</b>`}${f.rank && html`<img class="face" style="background:none" src="${f.rank}" alt="">`}</button>`;
  return html`<div class="row"><button class="icon-btn" data-act="closeFriends" aria-label="${t("back")}">${icon("back")}</button><div class="grow"><h2>${t("f_title")}</h2><div class="muted small">${d.phase === "on" ? t("f_online", d.list.filter(present).length) : t(d.phase === "error" ? "f_error" : "f_connecting")}</div></div></div>
    ${d.asks.length > 0 && html`<section class="card stack"><h2>${t("f_asks")}</h2>${d.asks.map(a => html`<div class="row small" data-key="a${a.id}"><span class="grow clip"><b>${a.name}</b><span class="tagline">#${a.tag}</span>${!a.incoming && html` <span class="muted">${t("f_sent")}</span>`}</span>${a.incoming && html`<button class="btn slim primary" data-act="friend" data-arg="accept|${a.id}">${t("f_accept")}</button>`}<button class="btn slim" data-act="friend" data-arg="remove|${a.id}">${t(a.incoming ? "f_refuse" : "cancel")}</button></div>`)}</section>`}
    ${d.list.length > 8 && html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search")}" value="${ui.query}" data-input="query" data-keep></div>`}
    ${near.length > 0 && html`<div class="card flush list">${near.map(row)}</div>`}${gone.length > 0 && html`<section class="stack"><h2>${t("f_off")}</h2><div class="card flush list">${gone.slice(0, ui.shown).map(row)}</div>${gone.length > ui.shown && html`<button class="btn wide" data-act="more">${t("show_more", Math.min(30, gone.length - ui.shown))}</button>`}</section>`}
    ${d.phase === "on" && !d.list.length && empty("users", t("f_none"))}
    <form class="row" data-submit="friendAdd"><input class="field grow" name="label" placeholder="${t("e_name")}" maxlength="40" autocomplete="off" data-keep><button class="btn">${t("f_add")}</button></form>
    <section class="card flush list">${setting(t("f_follow"), t("f_follow_hint"), toggle(S.settings.valorant.friends, "set", t("f_follow"), "valorant.friends"))}</section><div class="muted small">${t("f_note")}</div>`;
}
function valTalk(f, lines) {
  return html`<div class="row"><button class="icon-btn" data-act="talk" data-arg="" aria-label="${t("back")}">${icon("back")}</button>${friendFace(f)}<div class="grow"><h2 class="clip">${f.name}<span class="tagline">#${f.tag}</span></h2><div class="muted small clip">${friendLine(f)}</div></div></div>
    <div class="chips line">${present(f) && html`<button class="chip" data-act="friendInvite" data-arg="${f.id}">${t("f_invite")}</button>`}${f.joinable && html`<button class="chip" data-act="friend" data-arg="join|${f.id}">${t("f_join")}</button>`}<button class="chip ${f.tell ? "on" : ""}" aria-pressed="${f.tell}" data-act="bell" data-arg="${f.id}">${icon("bell", "sm")}${t("f_bell")}</button><button class="chip" data-act="friendProfile" data-arg="${f.id}">${t("e_profile")}</button><button class="chip" data-act="friendRemove" data-arg="${f.id}">${t("remove")}</button></div>
    <div class="talk">${lines.length ? lines.map((l, i) => html`<div class="line ${l.mine ? "mine" : ""}" data-key="l${l.id}"><span>${l.text}</span><small class="num">${fmt.date(l.at)}</small></div>`) : html`<div class="muted small">${t("f_no_talk")}</div>`}</div>
    <form class="row write" data-submit="friendSend"><input class="field grow" name="label" placeholder="${t("f_write")}" maxlength="1000" autocomplete="off" data-keep><button class="btn primary">${t("f_send")}</button></form>`;
}
/** Tells each engine whether its live screen or its friends are being looked at: it only talks to Riot's servers then. */
const watching = {};
function watchLive() {
  for (const a of accounts("valorant")) for (const what of ["live", "friends"]) {
    const key = `${what} ${a.key}`, on = onScreen.has(key);
    if (!!watching[key] !== on) { watching[key] = on; within(a.key, () => { engine.call("valorant." + what, { on }).catch(() => {}); }); }
  }
}
const mailKind = m => TEXT["ml_" + m.kind] ? t("ml_" + m.kind) : m.kind.replace(/_/g, " ").replace(/^./, c => c.toUpperCase());
/** The game's inbox. */
const mailSheet = () => html`<div role="dialog" aria-label="${t("m_title")}"><div class="row"><h2 class="grow">${t("m_title")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div><div class="scroll">${S.valorant.mail.length ? html`<div class="list">${S.valorant.mail.map(m => html`<div class="row top" data-key="l${m.id}"><div class="grow"><b>${m.title || mailKind(m)}</b>${m.text && html`<div class="small">${m.text}</div>`}<div class="muted small">${[m.title && mailKind(m), fmt.date(m.at)].filter(Boolean).join(" · ")}</div></div><button class="btn slim" data-act="deleteMail" data-arg="${m.id}">${t("delete")}</button></div>`)}</div>` : empty("mail", t("m_none"))}</div></div>`;
/** The region's best players of this act. */
function valBoard() {
  const b = ui.board;
  return html`<div class="row"><button class="icon-btn" data-act="closeBoard" aria-label="${t("back")}">${icon("back")}</button><div class="grow"><h2>${t("r_title")}</h2><div class="muted small">${b.players ? `${b.act} · ${t("r_total", fmt.number(b.total))}` : ""}</div></div></div>
    <form class="searchbox" data-submit="boardFind">${icon("search")}<input class="field" type="search" name="label" placeholder="${t("r_find")}" data-keep></form>
    ${!b.players ? empty("refresh", t("loading")) : !b.players.length ? empty("search", t("no_match")) : html`<div class="card flush list">${b.players.map(p => html`<button class="row ${p.me ? "on" : ""}" style="width:100%" data-key="l${p.place}" ${raw(p.id && !p.me ? "" : "disabled")} data-act="profile" data-arg="${p.id}"><b class="num" style="min-width:44px">${p.place}</b>${p.rank && html`<img class="face" style="background:none" src="${p.rank}" alt="" loading="lazy">`}<span class="grow clip">${p.me ? t("you") : p.name || t("r_hidden")}</span><span class="num" style="text-align:right"><b>${fmt.number(p.rr)} RR</b><span class="muted small" style="display:block">${t("v_wins", p.wins)}</span></span></button>`)}</div>
      ${!b.query && b.players.length < b.total && html`<button class="btn wide" data-act="boardMore">${t("show_more", 100)}</button>`}`}`;
}
/** A player who shows their name. */
function valWho() {
  const p = ui.who, back = html`<div class="row"><button class="icon-btn" data-act="closeWho" aria-label="${t("back")}">${icon("back")}</button><h2 class="grow clip">${p.name ? html`${p.name}<span class="tagline">#${p.tag}</span>` : t("loading")}</h2></div>`;
  if (p.error) return html`${back}${empty("alert", p.error)}`;
  if (!p.rank) return html`${back}${empty("refresh", t("loading"))}`;
  return html`${back}${rankCard(p.rank)}${actsRow(p.rank)}${p.matches.length > 0 && html`<section class="stack"><h2>${t("v_matches")}</h2><div class="card flush list">${p.matches.map(matchRow)}</div></section>`}`;
}
function valThings(all, loading) {
  const wished = new Set(S.valorant.wishlist), q = ui.query.trim().toLowerCase(), list = all.filter(x => (ui.valOnly !== "owned" || x.owned) && (ui.valOnly !== "wished" || wished.has(x.id)) && (!q || x.name.toLowerCase().includes(q)));
  return html`<div class="searchbox">${icon("search")}<input class="field" type="search" placeholder="${t("search")}" value="${ui.query}" data-input="query" data-keep></div>
    <div class="chips line">${[["", t("all")], ["owned", `${t("v_owned")} ${loading ? "" : all.filter(x => x.owned).length}`], ["wished", t("v_wished")]].map(([id, name]) => html`<button class="chip ${ui.valOnly === id ? "on" : ""}" aria-pressed="${ui.valOnly === id}" data-act="valOnly" data-arg="${id}">${name}</button>`)}</div>
    ${loading ? empty("refresh", t("loading")) : list.length ? html`<div class="skins">${list.slice(0, ui.shown).map(x => saleCard({ ...x, cost: 0, was: 0, plain: true }))}</div>` : empty("search", t("no_match"))}
    ${list.length > ui.shown && html`<div data-more></div>`}`;
}
function skinSheet() {
  const x = ui.skin, look = x.chromas && x.chromas[ui.look || 0], level = x.levels && x.levels[ui.level || 0], tier = S.valorant.tiers[x.tier], wished = S.valorant.wishlist.includes(x.id);
  const video = ui.look ? look.video : level && level.video, worn = S.valorant.owned.includes(x.id) && S.valorant.loadout && S.valorant.loadout.guns.find(g => g.weapon === x.weapon);
  return html`<div role="dialog" aria-label="${x.name}"><div class="row"><div class="grow"><h2 class="clip2">${x.name}</h2><div class="muted small">${[x.weapon, tier && tier.name, x.price ? `≈ ${fmt.number(x.price)} VP` : ""].filter(Boolean).join(" · ")}</div></div><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>
    <div class="scroll stack">${video ? html`<video src="${video}" controls playsinline preload="metadata"></video>` : html`<img src="${look && look.image || x.image}" alt="" style="width:100%;height:150px;object-fit:contain;background:none">`}
      ${x.chromas && x.chromas.length > 1 && html`<div class="looks">${x.chromas.map((c, i) => html`<button class="${(ui.look || 0) === i ? "on" : ""}" data-act="look" data-arg="${i}" aria-label="${c.name}"><img src="${c.swatch || c.image}" alt="" style="object-fit:${c.swatch ? "cover" : "contain"}"></button>`)}</div>`}
      ${x.levels && x.levels.length > 1 && html`<div class="chips">${x.levels.map((l, i) => html`<button class="chip ${!ui.look && (ui.level || 0) === i ? "on" : ""}" data-act="skinLevel" data-arg="${i}">${i + 1}${l.kind && ` · ${TEXT["l_" + l.kind] ? t("l_" + l.kind) : l.kind}`}</button>`)}</div>`}
      ${x.seen && html`<div class="muted small">${x.seen.length ? t("v_seen", `${x.seen.length}× · ${new Date(x.seen[0] + "T12:00").toLocaleDateString(lang())}`) : t("v_never_seen")}</div>`}</div>
    ${worn && html`<button class="btn primary wide" data-act="gear" data-arg="${worn.id}|${x.id}">${t("equip")}</button>`}
    <button class="btn wide ${wished || worn ? "" : "primary"}" data-act="wish" data-arg="${x.id}">${icon("heart", "sm" + (wished ? " fill" : ""))}${t(wished ? "v_unwish" : "v_wish")}</button></div>`;
}

const dstPage = () => {
  const list = accounts("steam");
  if (!list.length) return html`<section class="card stack"><div>${t("dst_pitch")}</div><button class="btn primary wide" data-act="go" data-arg="steam">${t("go_steam")}</button></section>`;
  return html`${list.map(a => accountFold(a, "dst", { line: dstLine, control: dstSwitch, body: dstAccount, again: () => html`<button class="btn primary wide" data-act="account" data-arg="steam|${a.id}">${t("go_steam")}</button>` }))}${addButton("addAccount", "steam")}`;
};
function dstAccount() {
  const d = S.dst, s = S.settings.dst;
  return html`
    <section class="card now stack"><div class="row"><span class="svc">${icon("dst")}</span><div class="grow"><h2>${status("d_", d.status)}</h2><div class="muted small">${t("week")}: ${d.timed}/${d.limit} · ${t("resets")} ${until(d.resetAt)}</div></div></div>
      <div class="slots" role="img" aria-label="${d.timed}/${d.limit}">${Array.from({ length: d.limit }, (_, i) => html`<i class="${i < d.timed ? "on" : ""}">${icon(i < d.timed ? "check" : "dst", "sm")}</i>`)}</div>
      ${d.status.code === "retrying" && html`<div class="muted small">${d.status.arg}</div>`}
      ${!d.official && html`<div class="muted small">${t("own_count")}</div>${d.canReadKlei && html`<button class="btn wide" data-act="connectKlei">${icon("link", "sm")}${t("connect_klei")}</button>`}`}</section>
    <section class="pair num">${[["next_signal", d.status.code === "running" ? until(d.nextTick) : "–"], ["last_daily", d.lastDaily ? new Date(d.lastDaily).toLocaleDateString(lang(), { day: "2-digit", month: "short" }) : "–"], ["accrued", fmt.minutes(d.minutes)], ["items", d.items ? fmt.number(d.items) : "–"]].map(([k, v]) => html`<div class="card"><div class="muted small">${t(k)}</div><b style="font-size:20px">${v}</b></div>`)}</section>
    <section class="card">${setting(t("open_boxes"), t("open_boxes_hint"), toggle(s.autoOpen, "dstOpen", t("open_boxes")))}</section>
    ${d.gifts.length > 0 && html`<section class="stack"><h2>${t("received")}</h2><div class="card flush list">${d.gifts.map(g => html`<div class="row"><div class="grow"><b>${g.item}</b><div class="muted small">${t(g.source)}</div></div><span class="muted small">${fmt.ago(g.time)}</span></div>`)}</div></section>`}
    <div class="note">${icon("alert", "sm")}<div>${t("dst_pitch")}</div></div>`;
}

// ---------------------------------------------------------------- settings

function gameChips(key) {
  return html`<div class="chips">${S.settings.twitch[key].map((g, i) => html`<button class="chip" data-act="${key === "priority" ? "priority" : "exclude"}" data-arg="${g}">${key === "priority" && html`<b class="num">${i + 1}</b>`}<span class="clip">${g}</span>${icon("close", "sm")}</button>`)}<button class="chip" data-act="sheet" data-arg="${key}">${icon("plus", "sm")}${t("add_game")}</button></div>`;
}
const pick = (label, act, value, options) => html`<div class="stack" style="gap:8px"><div>${label}</div>${seg(act, value, options)}</div>`;
function twitchSettings() {
  const tw = S.settings.twitch;
  return html`${pick(t("mode"), "mode", tw.priorityMode, ["PRIORITY_ONLY", "ENDING_SOONEST", "LOW_AVAILABILITY"].map(m => [m, t(m)]))}
      <div class="stack"><div>${t("priority_games")}<div class="muted small">${t("priority_hint")}</div></div>${gameChips("priority")}</div>
      <div class="stack"><div>${t("ignored_games")}</div>${gameChips("exclude")}</div>
      ${setting(t("unlinked"), t("unlinked_hint"), toggle(tw.unlinked, "set", t("unlinked"), "twitch.unlinked"))}
      ${setting(t("badges"), "", toggle(tw.badges, "set", t("badges"), "twitch.badges"))}`;
}
function settingsPage() {
  const s = S.settings;
  return html`${pageHead(t("settings"))}
    ${S.app.battery === false && html`<section class="card row"><div class="grow"><b>${t("battery")}</b><div class="muted small">${t("battery_hint")}</div></div><button class="btn primary slim" data-act="battery">${t("allow")}</button></section>`}
    <section class="stack"><h2>${t("accounts")}</h2><div class="card flush list">
      ${Object.keys(SERVICES).map(service => { const list = accounts(service), sub = service === "steam" ? "Steam · DST" : SERVICES[service];
    return list.length ? list.map(a => html`<div class="row" data-acc="${a.key}" data-key="set-${a.key}">${badge(service)}<button class="row grow" data-act="editAccount" data-arg="${a.key}"><span class="grow"><b class="clip">${a.name}</b><span class="${a.out ? "bad" : "muted"} small">${a.out ? t("shop_signed_out") : sub}</span></span>${icon("chevron", "sm")}</button></div>`)
      : html`<div class="row" data-key="set-${service}">${badge(service)}<div class="grow"><b class="clip">${{ valorant: "Riot Games" }[service] || SERVICES[service]}</b><div class="muted small">${t("s_signed_out")}</div></div><button class="btn slim" data-act="signIn" data-arg="${service}">${t("sign_in")}</button></div>`; })}
      <div class="row">${addButton("chooseService")}</div></div></section>
    <section class="stack"><h2>${t("general")}</h2><div class="card flush list">
      ${pick(t("language"), "language", lang(), [["en", "English"], ["pt-BR", "Português"]])}
      ${pick(t("theme"), "theme", s.theme, [["dark", t("dark")], ["light", t("light")]])}
      ${setting(t("notifications"), t("notifications_hint"), toggle(s.notifications, "set", t("notifications"), "notifications"))}
      ${setting(t("wifi"), t("wifi_hint"), toggle(s.wifiOnly, "set", t("wifi"), "wifiOnly"))}
      ${setting(t("boot"), t("boot_hint"), toggle(s.startOnBoot, "set", t("boot"), "startOnBoot"))}</div></section>
    <section class="stack"><h2>Twitch</h2>${accounts("twitch").length > 1 ? html`<div class="muted small">${t("each_account_own")}</div>${accounts("twitch").map(a => accountFold(a, "set", { line: () => t(S.settings.twitch.priorityMode), again: twitchLogin, body: () => html`<div class="list">${twitchSettings()}<div class="row"><button class="btn wide" data-act="spread">${t("use_everywhere")}</button></div></div>` }))}`
      : html`<div class="card flush list">${twitchSettings()}</div>`}</section>
    <section class="stack"><h2>${t("about")}</h2><div class="card stack"><div class="row"><div class="grow">GameNap <span class="muted num">${S.app.version}</span></div>${S.update.supported && html`<button class="btn slim" data-act="checkUpdate">${S.update.version ? t("update_to", S.update.version) : t("check_updates")}</button>`}</div><div class="note">${icon("alert", "sm")}<div>${t("risk")}</div></div>
      <button class="btn wide" data-act="selftest">${icon("check", "sm")}${t("selftest")}</button>
      <button class="btn wide" data-act="sheet" data-arg="logs">${icon("list", "sm")}${t("logs")}</button></div></section>`;
}

// ---------------------------------------------------------------- bottom sheet

function sheetView() {
  if (ui.sheet === "logs") return html`<div role="dialog" aria-label="${t("logs")}"><div class="row"><h2 class="grow">${t("logs")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("done")}">${icon("close")}</button></div>
    <div class="scroll log">${S.log.slice(-200).reverse().map(([time, level, tag, text]) => html`<div class="${level}">${time} ${tag}: ${text}</div>`)}</div><div class="pair"><button class="btn primary" data-act="copyLog">${t("copy")}</button><button class="btn" data-act="call" data-arg="log.clear">${t("clear")}</button></div></div>`;
  if (ui.sheet === "skin") return skinSheet();
  if (ui.sheet === "buy") return buySheet();
  if (ui.sheet === "gear") return gearSheet();
  if (ui.sheet === "share") return shareSheet();
  if (ui.sheet === "guide") return guideSheet();
  if (ui.sheet === "mail") return mailSheet();
  if (ui.sheet === "live") return liveSheet();
  if (ui.sheet === "shuffle") return shuffleSheet();
  if (ui.sheet === "map") return mapSheet();
  if (ui.sheet === "preset") return presetSheet();
  if (ui.sheet === "aimGame") return aimGameSheet();
  if (ui.sheet === "aim" || ui.sheet === "aimSave") { const save = ui.sheet === "aimSave"; return html`<div role="dialog" aria-label="${t(save ? "save" : "a_paste")}"><div class="row"><h2 class="grow">${t(save ? "a_save" : "a_paste")}</h2><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>
    <form class="stack" data-submit="${save ? "aimSave" : "aimPaste"}"><label class="stack tight"><span>${t(save ? "name" : "a_code")}</span><input class="field" name="label" maxlength="${save ? 24 : 600}" placeholder="${save ? "" : "0;P;c;5;h;0;…"}" autocomplete="off" autocapitalize="off" data-keep></label><button class="btn primary wide">${t(save ? "save" : "a_use")}</button></form>
    ${save && (S.settings.crosshairs || []).some(x => aimOf(x) && Aim.same(aimOf(x), ui.aim)) && html`<button class="btn wide danger" data-act="aimDelete">${t("a_delete")}</button>`}</div>`; }
  if (ui.sheet === "add") return html`<div role="dialog" aria-label="${t("add_account")}"><div class="row"><div class="grow"><h2>${t("add_account")}</h2><div class="muted small">${t(ui.addOf ? "add_store_hint" : "add_account_hint")}</div></div><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>
    <div class="scroll"><div class="list">${Object.keys(ui.addOf ? SHOPS : SERVICES).map(id => html`<button class="row" style="width:100%" data-act="addAccount" data-arg="${id}">${badge(id)}<span class="grow"><b>${SERVICES[id]}</b><span class="muted small clip2">${accounts(id).length ? accounts(id).map(a => a.name).join(", ") : ui.addOf ? t("shop_what_" + id) : t("s_signed_out")}</span></span>${icon("chevron", "sm")}</button>`)}</div></div></div>`;
  if (ui.sheet === "account") {
    const service = baseOf(ui.edit), a = accounts(service).find(x => x.key === ui.edit);
    if (!a) return "";
    return html`<div role="dialog" aria-label="${a.name}"><div class="row">${face(a)}<div class="grow"><h2 class="clip">${a.name}</h2><div class="muted small">${SERVICES[service]}</div></div><button class="icon-btn" data-act="sheet" aria-label="${t("close")}">${icon("close")}</button></div>
      <form class="stack" data-submit="nameAccount"><label class="stack tight"><span>${t("nickname")}</span><input class="field" name="nick" maxlength="24" value="${a.name}" autocomplete="off" data-keep></label><div class="muted small">${t("nickname_hint")}</div><button class="btn primary wide">${t("save")}</button></form>
      ${a.out && html`<button class="btn wide" data-act="signIn" data-arg="${ui.edit}">${t("sign_in")}</button>`}
      <button class="btn wide danger" data-act="removeAccount" data-arg="${ui.edit}">${t("sign_out")}</button></div>`;
  }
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
const set = patch => engine.call("settings.set", patch).then(s => { ALL.settings = s; render(); });
const nest = (path, value) => path.split(".").reduceRight((v, k) => ({ [k]: v }), value);
const flip = (list, item) => list.includes(item) ? list.filter(x => x !== item) : [...list, item];
const refreshValorant = () => Promise.all(accounts("valorant").filter(a => !a.out).map(a => engine.call("valorant.refresh", { account: a.id }))).catch(() => {});
const steamSet = patch => set({ steam: patch });

/** A sheet is about the account whose button opened it. */
function openSheet(name) { ui.sheet = name; ui.sheetOf = here; ui.sheetQuery = ""; }
/** Matches, achievements and searches of every account go back to where they start. */
const closeAll = () => { for (const mine of Object.values(own)) { mine.match = mine.ach = null; mine.query = ""; mine.shown = 30; mine.picked.clear(); } };
/** Brings a drop-down into view once it is drawn. */
const show = key => setTimeout(() => { const e = document.querySelector(`[data-key="${key}"]`); if (e) e.scrollIntoView({ block: "start" }); }, 60);

const ACTIONS = {
  fold(arg) {
    const [key, on] = arg.split("|"), [area] = key.split(":"); setOpen(key, !!on);
    if (on && (key === "game:valorant" || area === "valorant")) return refreshValorant();
  },
  /** To one account's drop-down, opening what is around it. */
  account(arg) {
    const [area, id = ""] = arg.split("|"), page = GAMES[area] ? "games" : area;
    if (GAMES[area]) setOpen("game:" + area, true);
    setOpen(`${area}:${id}`, true);
    ui.sheet = null; if (ui.page !== page) ACTIONS.go(page);
    show(`fold-${area}:${id}`);
    if (area === "valorant") return refreshValorant();
  },
  chooseService(of) { ui.addOf = of; openSheet("add"); },
  async addAccount(service) {
    ui.sheet = null;
    const id = await engine.call("account.add", { service, account: "" }), key = seat(service, id);
    Object.assign(ALL, await plainCall("state")); // the new place, before its first news
    if (service === "steam") { ACTIONS.go("steam"); ui.adding = { service, id }; return; }
    return within(key, () => ACTIONS.signIn(key));
  },
  stopAdding() { const { id } = ui.adding; ui.adding = null; return plainCall("steam.cancel", { account: id }); },
  signIn(key) {
    const service = baseOf(key); ui.sheet = null;
    return within(key, () => service === "twitch" ? ACTIONS.twitchLogin() : service === "valorant" ? ACTIONS.valorantLogin() : service === "steam" ? ACTIONS.account(`steam|${idOf(key)}`) : ACTIONS.shopLogin(key));
  },
  editAccount(key) { ui.edit = key; openSheet("account"); },
  async nameAccount(form) { const name = form.nick.value; ui.sheet = null; await engine.call("account.name", { service: baseOf(ui.edit), account: idOf(ui.edit), name }); },
  removeAccount(key) {
    if (!confirm(t("confirm_sign_out", (accounts(baseOf(key)).find(a => a.key === key) || {}).name || ""))) return;
    ui.sheet = null;
    return engine.call("account.remove", { service: baseOf(key), account: idOf(key) });
  },
  spread: async () => { ALL.settings = await engine.call("settings.spread", { account: scope.twitch }); toast(t("used_everywhere")); },
  wantBuy(arg) {
    const [id, cost] = arg.split("|"), shop = S.valorant.shop;
    ui.buy = { ...[...shop.daily, ...shop.night, ...shop.accessories].find(x => x.id === id && x.cost === +cost), account: scope.valorant }; openSheet("buy");
  },
  async buy() {
    const x = ui.buy;
    if (x.busy) return; // one tap, one order
    x.busy = true;
    try {
      const { left } = await engine.call("valorant.buy", { item: x.id, cost: x.cost, currency: x.currency, account: x.account });
      if (ui.buy === x) ui.sheet = null;
      toast(t("bought", fmt.number(left)));
    } finally { x.busy = false; }
  },
  go(page) {
    if (GAMES[page]) { setOpen("game:" + page, true); show("fold-game:" + page); if (page === "valorant") refreshValorant(); page = "games"; }
    ui.page = page; ui.adding = null; closeAll(); render(); document.getElementById("page").scrollTop = 0;
    // what is free shows before signing in too
    if (page === "stores" && ALL.stores.shops.some(s => !s.busy && Date.now() - s.checkedAt > 3600e3)) return engine.call("stores.refresh");
  },
  storesTab(v) { ui.stores = v; ui.query = ""; },
  async valorantLogin() {
    const id = scope.valorant;
    if (engine.native) return engine.native.openStore(seat("valorant", id), "");
    ACTIONS.open(await engine.call("stores.loginUrl", { shop: "valorant" }));
    const url = prompt("https://playvalorant.com/opt_in#access_token=…"); if (url) await engine.call("valorant.token", { url, account: id });
  },
  valTab(v) { ui.val = v; ui.query = ""; ui.shown = 30; ui.match = null; return engine.call("valorant.refresh", v === "gear" ? { gear: true } : {}); },
  valOnly(v) { ui.valOnly = v; ui.shown = 30; }, valWeapon(w) { ui.valWeapon = ui.valWeapon === w ? "" : w; ui.shown = 30; },
  valMatches() { ui.valMatches = ui.valMatches + 15; }, bundle(id) { ui.bundle = id; },
  valKind(k) { ui.valKind = k; ui.query = ""; ui.valOnly = ""; ui.shown = 30; },
  /** One list for every account. */
  wish(id) { const on = !S.valorant.wishlist.includes(id); for (const a of accounts("valorant")) within(a.key, () => { S.valorant.wishlist = flip(S.valorant.wishlist, id); }); return engine.call("valorant.wish", { id, on }); },
  async match(id) { const mine = ui.match = { id }; ui.matchTab = "board"; ui.round = ui.step = ui.playing = 0; render(); show(`fold-valorant:${scope.valorant}`); try { Object.assign(mine, await engine.call("valorant.match", { id })); } catch (e) { mine.error = e.message; } },
  matchTab(v) { ui.matchTab = v; ui.playing = 0; }, round(i) { ui.round = +i; ui.step = 0; ui.playing = 0; },
  step(by) { ui.playing = 0; ui.step = Math.max(0, Math.min(ui.step + +by, ui.match.play[ui.round].events.length - 1)); }, toStep(i) { ui.playing = 0; ui.step = +i; },
  /** The round by itself, one event a second. */
  playRound() {
    const events = ui.match.play[ui.round].events, again = keep(), mine = ui.playing = ui.playing ? 0 : Date.now();
    if (!mine) return;
    if (ui.step >= events.length - 1) ui.step = 0;
    const next = () => again(() => { if (ui.playing !== mine || !ui.match) return; if (ui.step >= events.length - 1) ui.playing = 0; else { ui.step++; setTimeout(next, 1000); } render(); });
    setTimeout(next, 1000);
  },
  valQueue(q) { ui.valQueue = q; ui.valMatches = 15; }, valAll(key) { ui.valAll = ui.valAll === key ? "" : key; },
  async valOlder() { const again = keep(); ui.older = true; render(); try { const n = await engine.call("valorant.older"); again(() => { ui.valMatches += n; }); if (!n) toast(t("c_no_older")); } finally { again(() => { ui.older = false; }); } },
  closeMatch() { ui.match = null; },
  async skin(id) { const known = ((skinLists[here] || {}).skins || []).find(x => x.id === id) || { id, name: "" }; const mine = ui.skin = { ...known }; ui.look = 0; ui.level = 0; openSheet("skin"); render(); Object.assign(mine, await engine.call("valorant.skin", { id })); },
  async past() { ui.past = {}; ui.query = ""; ui.shown = 30; const again = keep(); render(); show(`fold-valorant:${scope.valorant}`); const x = await engine.call("valorant.past"); again(() => { if (ui.past) ui.past = x; }); },
  live() { ui.live = true; show(`fold-valorant:${scope.valorant}`); }, closeLive() { ui.live = false; ui.who = null; },
  liveWho(key) { ui.liveOf = +key; openSheet("live"); }, liveProfile(id) { ACTIONS.sheet(); return ACTIONS.profile(id); },
  mapSheet(id) { ui.mapOf = id; openSheet("map"); }, async mapPreset(preset) { await engine.call("valorant.mapPreset", { map: ui.mapOf, preset }); ACTIONS.sheet(); },
  async party(arg) { const [what, value] = arg.split("|"); if (what === "leave" && !confirm(t("e_leave") + "?")) return; ui.partyBusy = true; render(); try { await engine.call("valorant.party", { what, value }); } finally { ui.partyBusy = false; } },
  partyOpen(on) { return ACTIONS.party(`open|${on}`); }, partyCopy() { copy(S.valorant.live.party.code); },
  async partyInvite(form) { await engine.call("valorant.party", { what: "invite", value: form.label.value }); form.reset(); toast(t("e_invited")); },
  async partyJoin(form) { await engine.call("valorant.party", { what: "join", value: form.label.value }); form.reset(); },
  friends() { ui.friends = true; ui.query = ""; ui.shown = 30; show(`fold-valorant:${scope.valorant}`); }, closeFriends() { ui.friends = false; },
  async talk(id) { const go = keep(); await engine.call("valorant.friend", { what: "talk", id }); if (id) go(() => show(`fold-valorant:${scope.valorant}`)); },
  async friend(arg) { const [what, id] = arg.split("|"); await engine.call("valorant.friend", { what, id }); if (what === "join") toast(t("f_joined")); },
  friendRemove(id) { const f = S.valorant.friends.list.find(x => x.id === id); if (confirm(t("f_remove", f.name))) return ACTIONS.friend("remove|" + id); },
  async friendInvite(id) { const f = S.valorant.friends.list.find(x => x.id === id); await engine.call("valorant.party", { what: "invite", value: `${f.name}#${f.tag}` }); toast(t("e_invited")); },
  friendProfile(id) { ui.friends = false; ui.live = false; ui.val = "career"; return ACTIONS.profile(id); },
  async bell(id) { const f = S.valorant.friends.list.find(x => x.id === id); await engine.call("valorant.bell", { id, on: !f.tell }); if (!f.tell) toast(t("f_bell_on")); },
  async friendAdd(form) { await engine.call("valorant.friend", { what: "add", text: form.label.value }); form.reset(); toast(t("f_added")); },
  async friendSend(form) { const text = form.label.value; if (!text.trim()) return; form.reset(); try { await engine.call("valorant.friend", { what: "send", id: S.valorant.friends.talk.id, text }); } catch (e) { form.label.value = text; throw e; } },
  mail() { openSheet("mail"); }, async deleteMail(id) { await engine.call("valorant.deleteMail", { id }); toast(t("m_deleted")); },
  guide(id) { ui.guide = skinLists[`${here} ${ui.valKind}`].skins.find(x => x.id === id); openSheet("guide"); },
  async board() { const mine = ui.board = {}; render(); show(`fold-valorant:${scope.valorant}`); try { Object.assign(mine, await engine.call("valorant.leaderboard", { from: 0, query: "" })); } catch (e) { mine.players = []; mine.total = 0; throw e; } },
  async boardMore() { const b = ui.board, more = await engine.call("valorant.leaderboard", { from: b.players.length, query: "" }); b.players = [...b.players, ...more.players]; },
  async boardFind(form) { const query = form.label.value.trim(), mine = ui.board = { query }; render(); Object.assign(mine, await engine.call("valorant.leaderboard", { from: 0, query })); },
  closeBoard() { ui.board = null; }, closeWho() { ui.who = null; },
  async profile(id) { const mine = ui.who = { id }; render(); show(`fold-valorant:${scope.valorant}`); try { Object.assign(mine, await engine.call("valorant.profile", { id })); } catch (e) { mine.error = TEXT["x_" + e.message] ? t("x_" + e.message) : e.message; } },
  closePast() { ui.past = null; ui.query = ""; }, pastBy(v) { ui.pastBy = v; ui.shown = 30; },
  share(kind) { ui.share = kind; openSheet("share"); }, shareName(on) { ui.shareName = on; },
  async sendCard() {
    const card = document.querySelector(".sharecard"), pictures = [...card.querySelectorAll("img")];
    await Promise.race([Promise.all(pictures.map(i => i.complete || new Promise(done => { i.onload = i.onerror = done; }))), new Promise(done => setTimeout(done, 5000))]);
    const r = card.getBoundingClientRect();
    if (engine.native && engine.native.share) engine.native.share(r.x, r.y, r.width, r.height); else toast(t("s9_phone"));
  },
  aim() { const first = S.settings.crosshairDraft || (S.settings.crosshairs || [])[0]; ui.aim = first && aimOf(first) || Aim.parse("0;P;c;5;0l;4;0o;2;0a;1;0f;0;1b;0"); ui.aimAt = "P"; show(`fold-valorant:${scope.valorant}`); },
  closeAim() { ui.aim = null; }, aimAt(v) { ui.aimAt = v; },
  aimSet(on, arg) { const [section, key] = arg.split("|"); if (section === "S" || section === "A") ui.aim[""].s = 1; ui.aim[section][key] = +on; },
  /** Aiming down sights with a crosshair of its own starts as a copy. */
  aimSame(on) { ui.aim[""].s = 1; ui.aim[""].p = +on; if (!on && !Object.keys(ui.aim.A).length) ui.aim.A = { ...ui.aim.P }; },
  aimColor(i) { ui.aim[ui.aimAt].c = +i; if (ui.aimAt !== "P") ui.aim[""].s = 1; },
  aimCopy() { copy(Aim.code(ui.aim)); },
  aimLoad(i) { ui.aim = aimOf(S.settings.crosshairs[i]); },
  aimLine(c) { if (ui.aimAt === "A") ui.aim[""].s = 1; if (c === "000000") delete ui.aim.k[ui.aimAt]; else ui.aim.k[ui.aimAt] = c; },
  async aimGame() {
    const mine = ui.aimGame = { at: null, name: "" }; openSheet("aimGame"); render(); if (!S.settings.valorant.aim) return;
    try { const g = await engine.call("valorant.aims"); Object.assign(mine, g, { at: g.room ? -1 : null }); } catch (e) { mine.error = TEXT["x_" + e.message] ? t("x_" + e.message) : e.message; }
  },
  async aimAllow() { const go = keep(); await set({ valorant: { aim: true } }); return go(() => ACTIONS.aimGame()); },
  async aimWear(i) { const g = ui.aimGame; g.busy = true; render(); try { Object.assign(g, await engine.call("valorant.wearAim", { at: +i, was: g.list[i].name })); g.at = g.current; toast(t(g.open ? "a_sent_open" : "a_sent")); } finally { g.busy = false; } },
  async aimStop() { await engine.call("valorant.stopAim"); },
  aimPlace(i) { const g = ui.aimGame; g.at = +i; g.name = g.at < 0 ? "" : g.list[g.at].name; },
  aimEdit(i) { ui.aim = Aim.from(ui.aimGame.list[i]); ui.aimAt = "P"; ACTIONS.sheet(); },
  async aimSend(form) {
    const g = ui.aimGame, at = g.at; if (at === null || g.busy) return; g.busy = true; g.name = form.label.value; render();
    try { Object.assign(g, await engine.call("valorant.sendAim", { aim: Aim.full(ui.aim), name: g.name, at, was: at < 0 ? "" : g.list[at].name })); g.at = g.current; g.name = g.list[g.current].name; toast(t(g.open ? "a_sent_open" : "a_sent")); } finally { g.busy = false; }
  },
  async aimUndo() { const g = ui.aimGame; g.busy = true; render(); try { Object.assign(g, await engine.call("valorant.undoAim")); g.at = null; g.name = ""; toast(t("undone")); } finally { g.busy = false; } },
  aimPaste(form) { const aim = Aim.parse(form.label.value); if (!aim) return toast(t("a_bad")); ui.aim = aim; ACTIONS.sheet(); },
  aimSave(form) { const code = Aim.code(ui.aim), list = S.settings.crosshairs || [], mine = ui.aim; ACTIONS.sheet(); return set({ crosshairs: [{ name: form.label.value.trim() || `${t("a_title")} ${list.length + 1}`, code, outline: mine.k.P || "", ads: mine.k.A || "" }, ...list.filter(x => !aimOf(x) || !Aim.same(aimOf(x), mine))].slice(0, 40) }); },
  aimDelete() { const mine = ui.aim; ACTIONS.sheet(); return set({ crosshairs: S.settings.crosshairs.filter(x => !aimOf(x) || !Aim.same(aimOf(x), mine)) }); },
  /** `weapon`, `weapon|skin to start from`, `card`, `title` or `expression|slot`. */
  async gear(arg) {
    const [place, extra] = arg.split("|"), l = S.valorant.loadout, mine = ui.gear = { place };
    if (place === "expression") { mine.slot = +extra; mine.pick = l.wheel[extra].id; } else if (l[place]) mine.pick = l[place].id;
    else { const g = gunOf(place); Object.assign(mine, { skin: g.skin, level: g.level, chroma: g.chroma, buddy: g.buddy ? g.buddy.id : "" }); }
    openSheet("gear"); render();
    mine.list = (await engine.call("valorant.gear", { place })).slice();
    if (place === "card" || place === "title" || place === "expression") mine.list.sort((a, b) => (b.id === mine.pick) - (a.id === mine.pick) || a.name.localeCompare(b.name));
    else if (extra) ACTIONS.gearSkin(extra);
  },
  /** A skin at its best level, in the color it already has. */
  gearSkin(id) {
    const g = ui.gear, skin = g.list.find(x => x.id === id), now = gunOf(g.place);
    if (!skin) return;
    g.skin = id;
    g.level = id === now.skin ? now.level : skin.levels.filter(x => x.own).pop().id;
    g.chroma = id === now.skin ? now.chroma : skin.chromas[0].id;
  },
  gearLevel(id) { ui.gear.level = id; }, gearChroma(id) { ui.gear.chroma = id; }, gearPick(id) { ui.gear.pick = id; },
  async gearBuddies() {
    const g = ui.gear; g.buddies = !g.buddies; ui.sheetQuery = "";
    if (g.buddies && !g.buddyList) { render(); g.buddyList = (await engine.call("valorant.gear", { place: "buddy" })).slice().sort((a, b) => a.name.localeCompare(b.name)); }
  },
  gearBuddy(id) { ui.gear.buddy = id; ui.gear.buddies = false; ui.sheetQuery = ""; },
  async equip() {
    const g = ui.gear, change = gearChange();
    if (!change || g.busy) return;
    g.busy = true; render();
    try { await engine.call("valorant.equip", change); if (ui.gear === g && ui.sheet === "gear") ACTIONS.sheet(); toast(t("equipped")); } finally { g.busy = false; }
  },
  shuffleSheet() { ui.shuffle = ui.shuffle || new Set(); openSheet("shuffle"); }, shuffleTier(id) { if (!id) ui.shuffle.clear(); else if (!ui.shuffle.delete(id)) ui.shuffle.add(id); },
  async gearAll() { const g = ui.gear; g.all = !g.all; g.asking = true; render(); try { const list = await engine.call("valorant.gear", { place: g.buddies ? "buddy" : g.slot === undefined ? g.place : "expression", all: g.all }); if (g.buddies) g.buddyList = list; else g.list = list; } finally { g.asking = false; } },
  async gearShuffle() { if (ui.dressing) return; ui.dressing = true; render(); try { await engine.call("valorant.shuffle", { tiers: [...ui.shuffle] }); ACTIONS.sheet(); toast(t("equipped")); } finally { ui.dressing = false; } },
  async gearUndo() { await engine.call("valorant.undo"); toast(t("undone")); },
  preset(id) { ui.preset = id || null; openSheet("preset"); },
  async usePreset() { ui.dressing = true; render(); try { await engine.call("valorant.usePreset", { id: ui.preset }); ACTIONS.sheet(); toast(t("equipped")); } finally { ui.dressing = false; } },
  async savePreset(form) { const name = form.label.value; await (ui.preset ? engine.call("valorant.renamePreset", { id: ui.preset, name }) : engine.call("valorant.savePreset", { name })); ACTIONS.sheet(); toast(t("saved")); },
  async replacePreset() { const p = S.valorant.loadout.presets.find(x => x.id === ui.preset); await engine.call("valorant.savePreset", { id: p.id, name: p.name }); ACTIONS.sheet(); toast(t("saved")); },
  async deletePreset() { await engine.call("valorant.deletePreset", { id: ui.preset }); ACTIONS.sheet(); },
  look(i) { ui.look = +i; }, skinLevel(i) { ui.look = 0; ui.level = +i; },
  autoClaim: (on, shop) => set({ stores: { [shop]: { autoClaim: on } } }),
  async shopLogin(shop) {
    if (engine.native) return engine.native.openStore(shop, "");
    ACTIONS.open(await engine.call("stores.loginUrl", { shop })); // on a computer: the browser, then its answer
    const code = prompt("authorizationCode / …?code=");
    if (code) await engine.call("stores.code", { shop, code });
  },
  claim(arg) {
    const [shop, id] = arg.split("|"), s = S.stores.shops.find(x => x.id === shop);
    if (s.loggedIn && engine.native) return engine.native.openStore(shop, id);
    ACTIONS.open(s.offers.find(o => o.id === id).url);
  },
  open(url) { if (/^https:/.test(url)) engine.native ? engine.native.openUrl(url) : window.open(url, "_blank", "noopener"); },
  call(method) { return engine.call(method); },
  twitchTab(v) { ui.twitch = v; ui.query = ""; }, steamTab(v) { ui.steam = v; ui.query = ""; },
  async twitchLogin() {
    const id = scope.twitch;
    if (engine.native) return engine.native.twitchLogin(await engine.call("twitch.loginUrl"), id);
    const url = prompt("URL #access_token=…");
    if (url) await engine.call("twitch.token", { url, account: id });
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
    ui.picked.clear(); ui.ach = { app: +id, name: (S.library.find(g => g.id === +id) || {}).name || "" }; render(); show(`fold-steam:${scope.steam}`);
    const mine = ui.ach;
    try { Object.assign(mine, await engine.call("steam.achievements", { app: +id, language: lang() === "pt-BR" ? "brazilian" : "english" })); } catch (e) { mine.error = e.message === "Fail" ? t("ach_none") : e.message; }
  },
  closeAch() { ui.ach = null; ui.picked.clear(); },
  pick(id) { ui.picked.has(id) ? ui.picked.delete(id) : ui.picked.add(id); },
  pickAll() { if (ui.picked.size) ui.picked.clear(); else ui.ach.achievements.forEach(a => !a.unlocked && !a.protected && ui.picked.add(a.id)); },
  async applyAch(unlock) {
    const n = ui.picked.size, again = keep(), app = ui.ach.app;
    if (!confirm(t("confirm_unlock", n))) return;
    const done = await engine.call("steam.setAchievements", { app: ui.ach.app, changes: Object.fromEntries([...ui.picked].map(id => [id, !!unlock])) });
    toast(t("changed_n", done)); await again(() => ACTIONS.achievements(app));
  },
  async queueAch() {
    const items = ui.ach.achievements.filter(a => ui.picked.has(a.id) && !a.unlocked).map(a => ({ app: ui.ach.app, game: ui.ach.name, id: a.id, name: a.name, icon: a.icon }));
    const picked = ui.picked;
    await engine.call("steam.queue", { items }); picked.clear(); toast(t("queued_n", items.length));
  },
  sheet(name) { openSheet(name || null); },
  async selftest() { ui.test = null; openSheet("selftest"); render(); ui.test = await engine.call("diagnose"); },
  copyReport() { copy(ui.test.report); },
  connectKlei() { engine.native.connectKlei(scope.steam); },
  openSteam() { engine.native ? engine.native.openSteam() : window.open("https://steamcommunity.com", "_blank", "noopener"); },
  async checkUpdate() { if (!await engine.call("update.check")) toast(t("up_to_date")); },
  downloadUpdate: () => engine.call("update.download"),
  closeUpdate() { ALL.update.show = false; return engine.call("update.close"); },
  battery() { engine.native && engine.native.batteryExemption(); },
  copyLog() { copy(S.log.map(l => l.join(" ")).join("\n")); },
  language: v => set({ language: v }), theme: v => set({ theme: v }), mode: v => set({ twitch: { priorityMode: v } }),
  set(value, path) { return set(nest(path, value)); },
  guard: form => engine.call("steam.code", { code: form.code.value }),
  password: form => { ui.account = form.account.value; ui.approve = seat("steam", scope.steam); return engine.call("steam.password", { user: form.account.value, password: form.password.value }); },
};
/** Android back button: true if the app handled it. */
/** From a notification: a tab, a game, or one account of it (`valorant@2`). */
window.openPage = key => {
  const page = baseOf(key);
  if (!VIEWS[page] && !GAMES[page]) return;
  ui.page = GAMES[page] ? "games" : page;
  if (ALL.settings) run(...(page === "valorant" && accounts(page).length ? ["account", `valorant|${idOf(key)}`] : ["go", page]));
};
window.goBack = () => {
  const inside = Object.values(own).find(mine => mine.ach || mine.match || mine.aim || mine.past || mine.board || mine.who || mine.live || mine.friends);
  if (ALL.update.show) ACTIONS.closeUpdate(); else if (ui.sheet) ACTIONS.sheet(); else if (inside && (ui.page === "steam" || ui.page === "games")) { if (inside.who) inside.who = null; else inside.ach = inside.match = inside.aim = inside.past = inside.board = null, inside.live = inside.friends = false; inside.picked.clear(); }
  else if (ui.adding) ACTIONS.stopAdding(); else if (ui.page !== "home") ACTIONS.go("home"); else return false;
  render(); return true;
};

let toastTimer;
function toast(text) { const e = document.getElementById("toast"); e.textContent = text; e.classList.add("on"); clearTimeout(toastTimer); toastTimer = setTimeout(() => e.classList.remove("on"), 2600); }
/** The engine's reasons that have a text (`x_…`), else as they come. */
const failed = window.failed = text => toast(TEXT["x_" + text] ? t("x_" + text) : text);
async function run(name, ...args) { try { const r = ACTIONS[name](...args); render(); await r; render(); } catch (e) { failed(e.message); render(); } }
/** An element inside a `data-acc` acts on that account, whatever the page shows. */
const as = (e, block) => { const of = e.closest("[data-acc]"); return of ? within(of.dataset.acc, block) : block(); };
const act = (e, ...what) => as(e, () => run(...what));

document.addEventListener("click", e => {
  if (e.target.id === "sheet") return run("sheet");
  const b = e.target.closest("[data-act]");
  if (b && !b.disabled) act(b, b.dataset.act, b.dataset.arg);
});
document.addEventListener("change", e => { const d = e.target.dataset; if (d.change) act(e.target, d.change, e.target.type === "checkbox" ? e.target.checked : e.target.value, d.arg); });
document.addEventListener("input", e => {
  if (!e.target.dataset.aim) return;
  const [section, key] = e.target.dataset.aim.split("|"), color = e.target.type === "color";
  if (section === "k") return as(e.target, () => { ACTIONS.aimLine(e.target.value.slice(1).toUpperCase()); render(); });
  as(e.target, () => { const mine = ui.aim[section]; if (color) { mine.c = 8; mine[key] = e.target.value.slice(1).toUpperCase() + "FF"; } else mine[key] = +e.target.value; if (section !== "P") ui.aim[""].s = 1; });
  render();
});
document.addEventListener("input", e => { const k = e.target.dataset.input; if (k) { as(e.target, () => { ui[k] = e.target.value; ui.shown = 30; }); render(); } });
document.addEventListener("submit", e => { e.preventDefault(); act(e.target, e.target.dataset.submit, e.target); });
// a picture that doesn't come is hidden and asked for again: often the network was only waking up
document.addEventListener("error", e => {
  const i = e.target;
  if (i.tagName !== "IMG") return;
  i.dataset.failed = ""; i.tries = (i.tries || 0) + 1;
  if (i.tries <= 5) setTimeout(() => { if (i.isConnected) i.src = i.src; }, 500 * 2 ** i.tries);
}, true);
document.addEventListener("load", e => { if (e.target.tagName === "IMG") { delete e.target.dataset.failed; e.target.tries = 0; } }, true);

// ---------------------------------------------------------------- render

const VIEWS = { home: homePage, twitch: twitchPage, steam: steamPage, stores: storesPage, games: gamesPage, settings: settingsPage };
let lastPage;
function render() {
  if (!ALL.settings || !ALL.steam || !ALL.twitch || !ALL.dst || !ALL.stores || !ALL.valorant || !ALL.history) return;
  if (ui.adding && (ALL[seat(ui.adding.service, ui.adding.id)] || {}).loggedIn) { setOpen(`${ui.adding.service}:${ui.adding.id}`, true); ui.adding = null; }
  const root = document.documentElement;
  root.dataset.theme = S.settings.theme; root.lang = lang();
  const any = (service, on) => accounts(service).some(a => within(a.key, on));
  const live = { twitch: any("twitch", () => S.twitch.running && S.twitch.channel), steam: any("steam", () => S.steam.playing.kind !== "none"), games: any("steam", () => S.dst.status.code === "running") || any("valorant", () => LOUD.includes(S.valorant.live.phase)) };
  patch(document.getElementById("nav"), String(html`${Object.keys(PAGES).map(p => html`<button data-act="go" data-arg="${p}" class="${p === ui.page ? "on" : ""} ${live[p] ? "live" : ""}" ${color(p)} ${raw(p === ui.page ? 'aria-current="page"' : "")}>${icon(PAGES[p])}<span>${TITLES[p] || t(p)}</span></button>`)}`));
  const page = document.getElementById("page");
  page.style.setProperty("--c", COLORS[ui.page] ? `var(--${COLORS[ui.page]})` : "var(--accent)");
  if (lastPage !== ui.page) { page.textContent = ""; lastPage = ui.page; }
  onScreen.clear();
  patch(page, String(VIEWS[ui.page]()));
  watchLive();
  const sheet = document.getElementById("sheet");
  sheet.hidden = !ui.sheet;
  if (ui.sheet && ui.sheetOf) sheet.dataset.acc = ui.sheetOf; else delete sheet.dataset.acc;
  if (ui.sheet) patch(sheet, String(ui.sheetOf ? within(ui.sheetOf, sheetView) : sheetView())); else sheet.textContent = "";
  const modal = document.getElementById("modal");
  modal.hidden = !S.update.show;
  if (S.update.show) patch(modal, String(updateView())); else modal.textContent = "";
}
let frame;
/** Password accepted, Steam wants the approval: go straight to its app (once per sign-in, only from this screen). */
function openForApproval() {
  const guard = (ALL[ui.approve] || {}).guard;
  if (!ui.approve || !guard || !engine.native) return;
  ui.approve = false;
  if (guard.type === "confirm") engine.native.openSteam();
}
engine.listen((topic, data) => { ALL[topic] = data; if (baseOf(topic) === "steam") openForApproval(); if (!frame) frame = requestAnimationFrame(() => { frame = 0; render(); }); });
engine.call("state").then(all => { Object.assign(ALL, all); render(); });
