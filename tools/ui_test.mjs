// UI test: renders every screen in Chromium with sample data (no engine, no phone), clicks through it
// and saves screenshots. ~10 s.   node tools/ui_test.mjs [--serve]   (--serve: just open the demo)
import { createServer } from "node:http";
import { readFile, mkdir } from "node:fs/promises";
import { createRequire } from "node:module";
import { extname, join, normalize } from "node:path";
import { sampleState } from "./ui_sample.mjs";

const UI = new URL("../ui/", import.meta.url).pathname;
const OUT = new URL("../.dev/preview/", import.meta.url).pathname;
const TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8" };
const calls = [];
const merge = (a, b) => { for (const k in b) a[k] = b[k] && typeof b[k] === "object" && !Array.isArray(b[k]) ? merge({ ...a[k] }, b[k]) : b[k]; return a; };

/** One server per opened page, each with its own state: the scenarios run at the same time. */
const serveState = (state, port = 0) => new Promise(done => { const server = createServer(async (req, res) => {
  const path = new URL(req.url, "http://x").pathname;
  if (path === "/events") { res.writeHead(200, { "Content-Type": "text/event-stream" }); return res.write(": hi\n\n"); }
  if (path.startsWith("/api/")) {
    let body = ""; for await (const c of req) body += c;
    const method = path.slice(5), args = JSON.parse(body || "{}");
    calls.push([method, args]);
    if (method === "account.add" && args.service === "steam") state["steam@3"] = { ...state.steam, loggedIn: false, online: false, user: { name: "", avatar: "" }, status: { code: "signed_out", arg: "" }, playing: { kind: "none", apps: [], custom: "", since: 0 } };
    const ok = method === "state" ? state : method === "settings.set" ? merge(state.settings, args) : method === "steam.achievements" ? sampleState.achievements : method === "account.add" ? "3" : method === "valorant.buy" ? { paid: args.cost, left: 100 } : method === "valorant.skins" ? sampleState.skins : method === "valorant.skin" ? sampleState.skin(args.id) : method === "valorant.match" ? sampleState.match(args.id) : method === "diagnose" ? sampleState.diagnose : method === "steam.setAchievements" ? Object.keys(args.changes).length : null;
    res.writeHead(200, { "Content-Type": "application/json" }); return res.end(JSON.stringify({ ok }));
  }
  try {
    const file = join(UI, normalize(path === "/" ? "/index.html" : path));
    res.writeHead(200, { "Content-Type": TYPES[extname(file)] || "application/octet-stream" }); res.end(await readFile(file));
  } catch { res.writeHead(404); res.end(); }
}); server.listen(port, "127.0.0.1", () => done(`http://127.0.0.1:${server.address().port}/`)); });
if (process.argv.includes("--serve")) { console.log(await serveState(sampleState(), 8788)); await new Promise(() => {}); }

const { chromium } = createRequire(import.meta.url)("playwright");
await mkdir(OUT, { recursive: true });
const browser = await chromium.launch();
const failures = [];
/** The page sends its calls asynchronously: wait for the matching one. */
async function called(match, what, from = 0) {
  for (let i = 0; i < 100; i++) { if (calls.slice(from).some(([m, a]) => match(m, a))) return; await new Promise(r => setTimeout(r, 20)); }
  failures.push(what);
}
const check = (ok, what) => { if (!ok) failures.push(what); };

async function open({ width = 390, height = 844, change = () => {}, native = false } = {}) {
  const state = sampleState(); change(state);
  const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor: +process.env.SCALE || 1, locale: "pt-BR", hasTouch: true });
  page.on("pageerror", e => failures.push("page error: " + e.message));
  page.on("console", m => m.type() === "error" && failures.push("console: " + m.text()));
  // the Android bridge (MainActivity.Bridge), with the same engine behind it
  if (native) await page.addInitScript(() => { window.opened = 0; window.Native = { ready() {}, openSteam() { window.opened++; }, call(id, method, args) { fetch("/api/" + method, { method: "POST", body: args }).then(r => r.json()).then(answer => App.reply(id, answer)); } }; });
  // stand-in artwork: no network in the test, same picture every run
  await page.route(/^https:/, r => {
    const hue = [...r.request().url()].reduce((h, c) => (h * 31 + c.charCodeAt(0)) % 360, 7);
    r.fulfill({ contentType: "image/svg+xml", body: `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10" preserveAspectRatio="none"><defs><linearGradient id="g" x2="1" y2="1"><stop stop-color="hsl(${hue} 55% 48%)"/><stop offset="1" stop-color="hsl(${(hue + 50) % 360} 60% 22%)"/></linearGradient></defs><rect width="10" height="10" fill="url(#g)"/></svg>` });
  });
  page.setDefaultTimeout(5000); await page.goto(await serveState(state)); await page.waitForSelector("#page h1");
  return page;
}
async function shot(page, name) {
  const wide = await page.evaluate(() => { const p = document.getElementById("page"); return [...p.querySelectorAll("*")].filter(e => e.getBoundingClientRect().right > p.getBoundingClientRect().right + 1 && !e.closest(".frame,svg,.switch,.line")).slice(0, 3).map(e => e.className || e.tagName); });
  check(!wide.length, `${name}: wider than the screen: ${wide}`);
  const empty = await page.evaluate(() => /undefined|NaN|\[object|null\b/.exec(document.body.innerText)?.[0]);
  check(!empty, `${name}: shows "${empty}"`);
  await page.screenshot({ path: `${OUT}${name}.png` });
}
const go = (page, p) => page.click(`#nav [data-arg=${p}]`);

const jobs = [
  async () => {
    const page = await open();
    await shot(page, "home");
    await go(page, "twitch"); await shot(page, "twitch-now");
    await page.click("[data-arg=campaigns]");
    const cards = await page.locator("article").count();
    check(cards === 30, `campaign list shows 30 at first, got ${cards}`);
    await page.locator("article button").first().click(); await shot(page, "twitch-campaigns");
    await page.fill("[data-input=query]", "Jogo 17"); check(await page.locator("article").count() < 15, "search filters the campaigns");
    check(await page.evaluate(() => document.activeElement.value) === "Jogo 17", "typing keeps the focus while the list changes");
    await page.fill("[data-input=query]", ""); await page.click("[data-act=pauseCampaign]");
    await called((m, a) => m === "twitch.pause" && a.paused, "pause reaches the engine");
    await page.click("[data-arg=channels]"); await shot(page, "twitch-channels");
    // the 1.x app froze ~15 s here: re-rendering every campaign must stay cheap even on a slow phone
    await page.click("[data-arg=campaigns]");
    const cdp = await page.context().newCDPSession(page); await cdp.send("Emulation.setCPUThrottlingRate", { rate: 6 });
    const ms = await page.evaluate(() => { ui.filters.clear(); ui.shown = 1000; const t0 = performance.now(); render(); document.body.offsetHeight; const first = performance.now() - t0; const t1 = performance.now(); render(); return [first, performance.now() - t1].map(Math.round); });
    console.log(`170 campaigns at once, CPU 6x slower: first render ${ms[0]} ms, update ${ms[1]} ms`);
    check(ms[0] < 1500, `rendering 170 campaigns took ${ms[0]} ms`);
  },
  async () => {
    const page = await open();
    await go(page, "steam"); await shot(page, "steam-cards");
    await page.click("[data-arg=hours]"); await shot(page, "steam-hours");
    await page.click("[data-act=sheet]"); await page.waitForTimeout(50); await shot(page, "steam-choose");
    const before = calls.length; await page.locator("#sheet [data-act=hoursGame]").nth(6).click();
    await called((m, a) => m === "settings.set" && a.steam?.hoursApps?.length === 4, "choosing a game saves it", before);
    await page.locator("#sheet .primary").click(); check(await page.locator("#sheet").isHidden(), "sheet closes");
    await page.click("[data-arg=achievements]"); await shot(page, "steam-achievements");
    await page.locator("[data-act=achievements]").first().click(); await page.waitForSelector("[data-act=pick]");
    await page.locator("[data-act=pick]:not([disabled])").nth(5).click(); await page.locator("[data-act=pick]:not([disabled])").nth(6).click(); await shot(page, "steam-game");
    page.on("dialog", d => d.accept()); await page.click("[data-act=applyAch]"); 
    await called((m, a) => m === "steam.setAchievements" && Object.keys(a.changes).length === 2, "unlock sends the picked achievements");
    await page.waitForTimeout(50);
    check(await page.evaluate(() => App.back()) && await page.locator("#nav .on").getAttribute("data-arg") === "steam", "back leaves the game, not the app");
  },
  async () => {
    const page = await open();
    await go(page, "games"); await shot(page, "games"); await page.click("[data-act=openGame][data-arg=dst]"); await shot(page, "dst");
    const own = await open({ change: s => { s.dst = { ...s.dst, official: false, timed: 0, lastDaily: 0, gifts: [] }; } });
    await go(own, "games"); await own.click("[data-act=openGame][data-arg=dst]"); check(await own.locator("[data-act=connectKlei]").isVisible(), "offers to connect Klei when counting alone"); await shot(own, "dst-own-count");
    await go(page, "settings"); await shot(page, "settings");
    await page.click("[data-act=selftest]"); await page.waitForSelector("#sheet .good"); await shot(page, "selftest"); await page.click("#sheet [data-act=sheet]");
    check((await page.innerText("#nav")).includes("Settings"), "English is the default");
    await page.click("[data-act=language][data-arg=pt-BR]"); await page.waitForFunction(() => document.querySelector("#nav").innerText.includes("Ajustes")); await shot(page, "settings-pt");
    await page.click("[data-act=theme][data-arg=light]"); await go(page, "home"); await shot(page, "home-light-pt");
    await go(page, "steam"); await shot(page, "steam-pt");
  },
  async () => {
    const signedOut = s => { s.twitch = { ...s.twitch, loggedIn: false, running: false, channel: null, drops: [], queue: [], status: { code: "stopped", arg: "" } }; s.campaigns = []; s.channels = []; s.steam = { ...s.steam, loggedIn: false, online: false, status: { code: "signed_out", arg: "" }, playing: { kind: "none", apps: [], since: 0, custom: "" } }; s.library = []; s.dst = { ...s.dst, running: false, timed: 0, gifts: [], status: { code: "stopped", arg: "" } }; s.history = { events: [], drops: 0, cards: 0, gifts: 0, seconds: 0, secondsByDay: {} }; s.settings.dst.enabled = s.settings.steam.cards = false; };
    const page = await open({ change: signedOut });
    await shot(page, "first-run"); await go(page, "twitch"); await shot(page, "twitch-login"); await go(page, "steam"); await shot(page, "steam-login");
    await go(page, "games"); await page.click("[data-act=openGame][data-arg=dst]"); await page.locator(".switch input").first().click(); await page.waitForSelector("[name=account]"); check(!calls.some(([m, a]) => m === "settings.set" && a.dst?.enabled), "DST without Steam leads to the Steam sign-in");
    await page.fill("[name=account]", "someone"); await page.evaluate(() => render()); check(await page.inputValue("[name=account]") === "someone", "typed text survives an engine update");
    const qr = await open({ change: s => { signedOut(s); s.steam.status = { code: "qr", arg: "" }; s.steam.qr = sampleState.qr; } });
    await go(qr, "steam"); await shot(qr, "steam-qr");
    const guard = await open({ change: s => { signedOut(s); s.steam.status = { code: "guard", arg: "confirm" }; s.steam.guard = { type: "confirm", canType: true }; } });
    await go(guard, "steam"); await shot(guard, "steam-guard");
    const phone = await open({ change: signedOut, native: true });
    await go(phone, "steam"); await phone.fill("[name=account]", "someone"); await phone.fill("[name=password]", "secret"); await phone.locator("form .primary").click();
    await called((m, a) => m === "steam.password" && a.user === "someone" && !a.account, "password sign-in reaches the engine");
    const push = guard => phone.evaluate(g => App.push("steam", { ...S.steam, status: { code: "guard", arg: g.type }, guard: g }), guard);
    await push({ type: "confirm", canType: true }); await push({ type: "confirm", canType: true });
    check(await phone.evaluate(() => opened) === 1, "the Steam app opens once for the approval");
    const failed = await open({ change: s => { signedOut(s); s.steam.status = { code: "error", arg: "wrong_password" }; } });
    await go(failed, "steam"); await shot(failed, "steam-error");
  },
  async () => {
    const page = await open({ native: true });
    await page.evaluate(() => { window.stores = []; window.Native.openStore = (...a) => stores.push(a.join()); });
    await go(page, "stores"); await shot(page, "stores-free");
    check(await page.locator("[data-act=claim]").count() === 1, "only the game that needs the user has a button");
    await page.click("[data-act=claim]"); check(await page.evaluate(() => stores.join("|")) === "epic,ns:2", "claiming opens the store on that game");
    await page.locator("[data-change=autoClaim]").first().click();
    await called((m, a) => m === "settings.set" && a.stores?.epic?.autoClaim === false, "automatic claims can be switched off");
    await page.click("[data-act=storesTab][data-arg=library]"); await shot(page, "stores-library");
    check(await page.locator(".libhead h2").allInnerTexts().then(String) === "Epic Games,GOG,Steam", "the library is grouped by store");
    check((await page.innerText(".chips")).replace(/\s+/g, " ") === "All 230 Epic 214 GOG 4 Steam 12", "each store tells how many games it has: " + await page.innerText(".chips"));
    await page.click("[data-act=library][data-arg=gog]"); await shot(page, "stores-library-gog");
    check(String(await page.locator(".list .clip2").allInnerTexts()) === "Ábaco Místico,Beneath a Steel Sky,Circle Empires,The Witcher 3: Wild Hunt", "one store's games, A to Z");
    await page.click("[data-act=library][data-arg='']");
    for (let i = 0; i < 12; i++) { await page.evaluate(() => { const p = document.getElementById("page"); p.scrollTop = p.scrollHeight; }); await page.waitForTimeout(40); }
    check(await page.locator(".list .row").count() === 230, "scrolling shows every game, got " + await page.locator(".list .row").count()); await shot(page, "stores-library-end");
    const gap = await page.evaluate(() => document.querySelectorAll(".libhead")[2].getBoundingClientRect().top - document.getElementById("page").getBoundingClientRect().top); check(Math.abs(gap) < 1, `the store's name stays at the very top, got ${gap}`);
    const big = await open({ change: s => { s.storeLibrary = Array.from({ length: 1500 }, (_, i) => ({ shop: "epic", id: "b" + i, title: "Game " + i, image: "", minutes: 0, added: 0 })); } });
    await go(big, "stores"); await big.click("[data-act=storesTab][data-arg=library]"); const slow = await big.context().newCDPSession(big); await slow.send("Emulation.setCPUThrottlingRate", { rate: 6 });
    const cost = await big.evaluate(() => { ui.shown = 2000; render(); document.body.offsetHeight; const t0 = performance.now(); render(); return Math.round(performance.now() - t0); }); console.log(`1500 games on screen, CPU 6x slower: update ${cost} ms`); check(cost < 700, `updating 1500 games took ${cost} ms`);
    await page.fill("[data-input=query]", "witcher"); check(String(await page.locator(".libhead h2").allInnerTexts()) === "GOG,Steam", "search looks in every store and hides the ones without it");
    const signedOut = s => { for (const shop of s.stores.shops) { Object.assign(shop, { loggedIn: false, user: "", games: 0, nextCheck: 0, checkedAt: 0 }); shop.offers.forEach(o => o.state !== "upcoming" && (o.state = "free")); } s.storeLibrary = []; };
    const half = await open({ native: true, change: s => { Object.assign(s.stores.shops[1], { loggedIn: false, user: "", games: 0, offers: [] }); } });
    await go(half, "stores"); check(await half.locator("[data-act=shopLogin]").count() === 1, "the other store can still be connected"); await half.evaluate(() => document.getElementById("page").scrollTop = 1e6); await shot(half, "stores-one");
    const out = await open({ native: true, change: signedOut });
    const before = calls.length; await out.evaluate(() => App.open("stores")); await out.waitForSelector("[data-act=shopLogin]"); await shot(out, "stores-login");
    await called(m => m === "stores.refresh", "opening the tab looks for free games", before);
    await out.evaluate(() => { window.stores = []; window.Native.openStore = (...a) => stores.push(a.join()); }); await out.locator("[data-act=shopLogin]").nth(1).click();
    check(await out.evaluate(() => stores.join("|")) === "gog,", "sign in opens the store's own page");
  },
  async () => {
    const page = await open({ change: s => { s.settings.language = "pt-BR"; } }), open1 = () => page.locator("[data-act=openGame][data-arg=valorant]");
    await go(page, "games");
    const arrow = () => open1().locator("svg").last().innerHTML(), closed = await arrow();
    check(closed.includes("M6 15l6-6 6 6"), "a closed game shows an arrow up"); check(await page.locator(".game .inside").count() === 0, "games start closed");
    await open1().click(); check((await arrow()).includes("M6 9l6 6 6-6"), "an open game shows an arrow down");
    await called(m => m === "valorant.refresh", "opening the game reads what is old"); await shot(page, "valorant-shop");
    await page.evaluate(() => { document.getElementById("page").scrollTop = 430; }); await shot(page, "valorant-scrolled"); await page.evaluate(() => { document.getElementById("page").scrollTop = 0; });
    await page.locator("[data-act=wish]").nth(1).click(); await called((m, a) => m === "valorant.wish" && a.id === "s5" && a.on, "the heart wishes a skin");
    await page.locator("[data-act=skin]").first().click(); await page.waitForSelector("#sheet .looks"); await shot(page, "valorant-skin"); await page.click("#sheet [data-act=sheet]");
    await page.click("[data-act=bundle]"); check(await page.locator(".skin").count() === 10, "a bundle shows its items");
    await page.click("[data-act=valTab][data-arg=career]"); await shot(page, "valorant-career");
    await page.locator("[data-act=match]").first().click(); await page.waitForSelector(".score"); await shot(page, "valorant-match"); check(await page.evaluate(() => App.back()) && await page.locator("[data-act=match]").count() === 5 && await page.locator(".match").count() === 7, "back leaves the match");
    await page.click("[data-act=valTab][data-arg=pass]"); await shot(page, "valorant-pass");
    await page.click("[data-act=valTab][data-arg=skins]"); await page.waitForSelector(".skins .skin"); await shot(page, "valorant-skins");
    await page.click("[data-act=valOnly][data-arg=wished]"); check(await page.locator(".skins .skin").count() === 3, "wished skins only, the new one too");
    await page.click("[data-act=valOnly][data-arg='']"); await page.click("[data-act=valWeapon][data-arg=Vandal]"); check(await page.locator(".skins .skin").count() === 2, "one weapon only");
    await page.click("[data-act=valTab][data-arg=pass]"); await page.click("[data-act=openGame][data-arg=dst]"); await page.setViewportSize({ width: 390, height: 2100 }); await shot(page, "games-both");
    check(await page.evaluate(() => { const [a, b] = document.querySelectorAll(".game.open"); return a.querySelector(".inside").getBoundingClientRect().bottom <= a.getBoundingClientRect().bottom && a.getBoundingClientRect().bottom < b.getBoundingClientRect().top && getComputedStyle(a).backgroundColor !== getComputedStyle(b).backgroundColor; }), "two open games are two boxes, each in its color");
    await page.click("[data-act=openGame][data-arg=dst]"); await page.setViewportSize({ width: 390, height: 844 });
    await open1().click(); check(await page.locator(".game .inside").count() === 0, "it closes again");
    await go(page, "twitch"); await page.click("[data-arg=campaigns]"); for (let i = 0; i < 2; i++) await page.locator("[data-act=openCampaign]").first().click();
    await go(page, "games"); check(await page.locator(".game").count() === 2, "games still open after a Twitch campaign was opened and closed");
    const out = await open({ native: true, change: s => { s.valorant = { ...s.valorant, loggedIn: false, shop: null, rank: null, matches: [], pass: null, owned: [], days: [] }; } });
    await out.evaluate(() => { window.stores = []; window.Native.openStore = (...a) => stores.push(a.join()); App.open("valorant"); }); await out.waitForSelector("[data-act=valorantLogin]"); await shot(out, "valorant-login");
    await out.click(".inside [data-act=valorantLogin]"); check(await out.evaluate(() => stores.join()) === "valorant,", "sign in opens Riot's page");
  },
  async () => {
    const page = await open({ change: s => { s.settings.language = "pt-BR"; sampleState.family(s); } }), acc = (service, id) => page.click(`#page .accounts [data-arg="${service}|${id}"]`);
    await page.setViewportSize({ width: 390, height: 2300 }); await shot(page, "family-home");
    check(await page.locator('[data-key="twitch"] .list > div').count() === 2, "home lists both Twitch accounts");
    let from = calls.length;
    await page.locator('[data-acc="twitch@2"] .switch input').first().click({ force: true }); await called((m, a) => m === "settings.set" && a.account === "2" && "enabled" in a.twitch, "a switch on the home screen is that account's own", from);
    from = calls.length; await page.locator('[data-acc="twitch"] .switch input').first().click({ force: true }); await called((m, a) => m === "settings.set" && !a.account && a.twitch, "and the first account's needs no number", from);
    await page.setViewportSize({ width: 390, height: 844 });
    await go(page, "twitch"); check(await page.locator("#page section.card").count() === 2, "Twitch opens on both accounts"); await shot(page, "family-twitch");
    await acc("twitch", "2"); await page.click("[data-arg=campaigns]"); check(await page.locator("article").count() <= 2, "one account shows its own campaigns"); await shot(page, "family-twitch-one");
    from = calls.length; await page.locator("[data-act=pauseCampaign]").first().click(); await called((m, a) => m === "twitch.pause" && a.account === "2", "its buttons act on it", from);
    check(await page.evaluate(() => App.back()) && await page.locator("#page .accounts .chip.on").innerText() === "Todas", "back returns to all accounts");
    await go(page, "steam"); await shot(page, "family-steam"); await acc("steam", "2"); await shot(page, "family-steam-one");
    await go(page, "stores"); await page.setViewportSize({ width: 390, height: 1500 }); await shot(page, "family-stores");
    from = calls.length; await page.click('[data-act=claim][data-arg^="epic|"]'); await page.click("[data-act=storesTab][data-arg=library]"); await shot(page, "family-library");
    const all = await page.locator('[data-key="lib-epic"] .list > .row').count();
    check(await page.locator('[data-key="lib-epic"] .owners').first().locator(".who").count() === 2, "a game of both accounts is one line with both owners");
    await page.click('[data-act=owner][data-arg="epic@2"]'); check(await page.locator('[data-key="lib-epic"] .list > .row').count() === 2 && all > 2, "the library of one account");
    await go(page, "games"); await page.click("[data-act=openGame][data-arg=valorant]"); await page.click("[data-act=openGame][data-arg=dst]"); await page.setViewportSize({ width: 390, height: 1500 }); await shot(page, "family-games");
    await page.click('.mine[data-arg="valorant|2"]'); check(await page.locator(".vcard").innerText().then(x => x.includes("Mana")), "one VALORANT account"); await shot(page, "family-valorant-one");
    from = calls.length; await page.locator("[data-act=wantBuy]").first().click(); check(await page.locator("#sheet [data-act=buy]").isDisabled(), "not enough balance: no button to press");
    await page.click("#sheet [data-act=sheet]"); await acc("valorant", ""); await page.locator("[data-act=wantBuy]").first().click(); await page.waitForSelector("#sheet [data-act=buy]"); await shot(page, "buy");
    check(!calls.slice(from).some(([m]) => m === "valorant.buy"), "nothing is bought before the last button");
    await page.locator("[data-act=buy]").click(); await called((m, a) => m === "valorant.buy" && a.cost > 0 && a.item && a.currency && !a.account, "buys on the account shown, at the price shown", from);
    await go(page, "settings"); await page.setViewportSize({ width: 390, height: 1900 }); await shot(page, "family-settings");
    await page.click('[data-act=editAccount][data-arg="twitch@2"]'); await shot(page, "family-account"); await page.fill("#sheet input", "Mana"); await page.click("#sheet .btn.primary"); await called((m, a) => m === "account.name" && a.account === "2" && a.name === "Mana", "nicknames");
    await page.click("[data-act=sheet][data-arg=add]"); await shot(page, "family-add"); await page.click('#sheet [data-act=addAccount][data-arg=steam]'); await page.waitForSelector("form[data-submit=password]"); check(await page.locator("#page h1").innerText() === "Adicionar conta", "a new Steam account signs in on its own form"); await shot(page, "family-steam-add");
    from = calls.length; await page.fill("[name=account]", "a"); await page.fill("[name=password]", "b"); await page.click("form[data-submit=password] button"); await called((m, a) => m === "steam.password" && a.account === "3", "the password goes to the new account's place", from);
    page.on("dialog", d => d.accept()); await go(page, "settings"); await page.click('[data-act=editAccount][data-arg="epic@2"]'); await page.click("#sheet [data-act=removeAccount]"); await called((m, a) => m === "account.remove" && a.service === "epic" && a.account === "2", "signs one account out");
    const phone = await open({ native: true, change: sampleState.family }); await phone.evaluate(() => { window.went = []; window.Native.openStore = (...a) => went.push(a.join()); window.Native.twitchLogin = (...a) => went.push(a[1]); App.open("valorant@2"); });
    await phone.waitForSelector(".vcard"); check(await phone.locator(".vcard").innerText().then(x => x.includes("Mana")), "a notification opens its own account");
    await go(phone, "stores"); await phone.click('[data-act=addAccount][data-arg=gog], [data-act=addAccount][data-arg=epic]'); await phone.waitForFunction(() => went.length); check(/^(epic|gog)@3,$/.test(await phone.evaluate(() => went[0])), "a new store account signs in apart: " + await phone.evaluate(() => went[0]));
  },
  async () => {
    const update = phase => ({ supported: true, version: "2.3.0", show: true, notes: ["GOG: login, resgate automático dos jogos grátis e a sua biblioteca", "Correções na conexão com a Steam"], size: 11e6, phase, percent: 43, problem: "HTTP 503" });
    const page = await open({ change: s => { s.update = update("idle"); s.settings.language = "pt-BR"; } });
    await page.waitForSelector("#modal .btn"); await shot(page, "update");
    const box = await page.locator("#modal > div").boundingBox(); check(box.height < 330 && box.width <= 320, `the update window stays small, got ${box.width}x${box.height}`);
    await page.click("#modal .btn"); await called(m => m === "update.download", "the button downloads the update");
    await page.evaluate(u => App.push("update", u), update("downloading")); await page.waitForSelector("#modal .btn:disabled"); await shot(page, "update-downloading");
    await page.evaluate(u => App.push("update", u), update("error")); await page.waitForSelector("#modal .bad");
    await page.click("#modal .close"); check(await page.locator("#modal").isHidden(), "X closes the window"); await called(m => m === "update.close", "closing is remembered");
    const light = await open({ change: s => { s.update = update("ready"); s.settings.theme = "light"; } }); await light.waitForSelector("#modal .btn"); await shot(light, "update-light");
    check(await light.evaluate(() => App.back()) && await light.locator("#modal").isHidden(), "back closes the window, not the app");
  },
  async () => {
    const wide = await open({ width: 1180, height: 760 }); await shot(wide, "wide-home"); await go(wide, "steam"); await shot(wide, "wide-steam");
    const small = await open({ width: 320, height: 600 }); await shot(small, "small-home"); await go(small, "steam"); await shot(small, "small-steam"); await go(small, "settings"); await shot(small, "small-settings"); await go(small, "games"); await small.click("[data-act=openGame][data-arg=valorant]"); await shot(small, "small-valorant"); await small.click("[data-act=openGame][data-arg=valorant]"); await small.click("[data-act=openGame][data-arg=dst]"); await shot(small, "small-dst");
  },
];
await Promise.all(jobs.map(j => j().catch(e => failures.push(e.message.split("\n").slice(0, 3).join(" ")))));
await browser.close();
console.log(failures.length ? "FAILED\n- " + failures.join("\n- ") : `UI ok, screenshots in ${OUT}`);
process.exit(failures.length ? 1 : 0);
