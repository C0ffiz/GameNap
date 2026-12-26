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
    const ok = method === "state" ? state : method === "settings.set" ? merge(state.settings, args) : method === "steam.achievements" ? sampleState.achievements : method === "ui.open" ? void (state.settings.open = { ...state.settings.open, [args.key]: args.on }) : method === "account.add" ? (args.service === "gog" && !state.stores.shops.some(s => s.id === "gog" && s.loggedIn) ? "" : "3") : method === "valorant.buy" ? { paid: args.cost, left: 100 } : method === "valorant.skins" ? sampleState.skins : method === "valorant.skin" ? sampleState.skin(args.id) : method === "valorant.things" ? sampleState.things(args.kind) : method === "valorant.gear" ? sampleState.gear(args.place, args.all) : method === "valorant.aims" ? { ...sampleState.aims(15, false), astray: true } : method === "valorant.wearAim" ? { ...sampleState.aims(15, true), current: args.at } : method === "valorant.sendAim" ? { ...sampleState.aims(15, true), open: true, current: args.at, list: sampleState.aims(15).list.map((x, i) => i === args.at ? { ...args.aim, name: args.name } : x) } : method === "valorant.undoAim" ? sampleState.aims(15, true) : method === "valorant.guide" ? sampleState.guide : method === "valorant.leaderboard" ? sampleState.leaderboard(args.from, args.query) : method === "valorant.profile" ? sampleState.profile(args.id) : method === "valorant.past" ? sampleState.past() : method === "valorant.stats" ? sampleState.stats(args.queue) : method === "valorant.older" ? 0 : method === "valorant.match" ? sampleState.match(args.id) : method === "diagnose" ? sampleState.diagnose : method === "steam.setAchievements" ? Object.keys(args.changes).length : null;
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
/** Runs in the page: times [work] five times, each beside a fixed piece of similar work, and tells how many times that one it costs.
 *  Milliseconds alone say more about the machine than about us: GitHub's vary by half from one day to the next. */
const weigh = work => { const reference = () => { const t = performance.now(), box = document.createElement("div"); box.innerHTML = Array.from({ length: 3000 }, (_, i) => `<div class="row" data-key="r${i}"><b class="clip">Game ${i}</b><span class="muted small">${i} h</span></div>`).join(""); document.body.append(box); box.offsetHeight; let n = 0; for (const e of box.querySelectorAll("*")) for (const a of e.attributes) n += a.value.length; box.remove(); return performance.now() - t; };
  const middle = all => all.sort((a, b) => a - b)[2], runs = Array.from({ length: 5 }, () => { const before = reference(), t = performance.now(); work(); const cost = performance.now() - t; return [cost, cost / ((before + reference()) / 2)]; });
  return { ms: Math.round(middle(runs.map(r => r[0]))), times: +middle(runs.map(r => r[1])).toFixed(2) }; };
const check = (ok, what) => { if (!ok) failures.push(what); };

async function open({ width = 390, height = 844, change = () => {}, native = false } = {}) {
  const state = sampleState(); change(state);
  const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor: +process.env.SCALE || 1, locale: "pt-BR", hasTouch: true });
  page.on("pageerror", e => failures.push("page error: " + e.message));
  page.on("console", m => m.type() === "error" && !m.text().includes("ERR_FAILED") && failures.push("console: " + m.text())); // ERR_FAILED: pictures a test refuses on purpose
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
  const wide = await page.evaluate(() => { const p = document.getElementById("page"); return [...p.querySelectorAll("*")].filter(e => e.getBoundingClientRect().right > p.getBoundingClientRect().right + 1 && !e.closest(".frame,svg,.switch,.line") && !e.parentElement.closest(".clip")).slice(0, 3).map(e => e.className || e.tagName); });
  check(!wide.length, `${name}: wider than the screen: ${wide}`);
  const cut = await page.evaluate(() => [...document.querySelectorAll(".seg")].filter(e => e.scrollWidth > e.clientWidth + 1).map(e => e.innerText.replace(/\s+/g, " ")));
  check(!cut.length, `${name}: tabs that don't fit: ${cut}`);
  const empty = await page.evaluate(() => /undefined|NaN|\[object|null\b/.exec(document.body.innerText)?.[0]);
  check(!empty, `${name}: shows "${empty}"`);
  await page.screenshot({ path: `${OUT}${name}.png` });
}
/** Opens or closes a drop-down by its key: "game:valorant", "twitch:2", "lib:gog"… */
const fold = (page, key) => page.locator(`[data-act=fold][data-arg^="${key}|"]`).first().click();
const inside = (page, key) => page.locator(`[data-key="fold-${key}"] > .inside`);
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
    await page.evaluate(() => { within("twitch", () => { ui.filters.clear(); ui.shown = 1000; }); render(); });
    const first = await page.evaluate(`(${weigh})(() => { document.getElementById("page").textContent = ""; render(); document.body.offsetHeight; })`), again = await page.evaluate(`(${weigh})(render)`);
    console.log(`170 campaigns at once, CPU 6x slower: from nothing ${first.ms} ms (${first.times}x the reference), update ${again.ms} ms (${again.times}x)`);
    check(first.times < 1.4, `drawing 170 campaigns took ${first.times} times the reference`);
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
    await go(page, "games"); await shot(page, "games"); await fold(page, "game:dst"); await shot(page, "dst");
    const own = await open({ change: s => { s.dst = { ...s.dst, official: false, timed: 0, lastDaily: 0, gifts: [] }; } });
    await go(own, "games"); await fold(own, "game:dst"); check(await own.locator("[data-act=connectKlei]").isVisible(), "offers to connect Klei when counting alone"); await shot(own, "dst-own-count");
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
    await go(page, "games"); await fold(page, "game:dst"); await page.click(".inside .inside [data-act=account]"); await page.waitForSelector("[name=account]"); check(!calls.some(([m, a]) => m === "settings.set" && a.dst?.enabled), "DST without Steam leads to the Steam sign-in");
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
    check(await page.locator("#page .fold h2").allInnerTexts().then(String) === "conta_epic,conta_gog,Conta Teste" && await page.locator(".fold .inside").count() === 0, "the library has a drop-down per account");
    check(/Epic Games · 214[^]*GOG · 4[^]*Steam · 12/.test(await page.innerText("#page")), "each account tells its store and how many games it has");
    await fold(page, "lib:gog"); await shot(page, "stores-library-gog");
    check(String(await page.locator(".list .clip2").allInnerTexts()) === "Ábaco Místico,Beneath a Steel Sky,Circle Empires,The Witcher 3: Wild Hunt", "one store's games, A to Z");
    await fold(page, "lib:epic"); await fold(page, "lib:steam");
    for (let i = 0; i < 12; i++) { await page.evaluate(() => { const p = document.getElementById("page"); p.scrollTop = p.scrollHeight; }); await page.waitForTimeout(40); }
    check(await page.locator(".list .row").count() === 230, "scrolling shows every game, got " + await page.locator(".list .row").count()); await shot(page, "stores-library-end");
    const gap = await page.evaluate(() => document.querySelector('[data-key="fold-lib:steam"] > .row').getBoundingClientRect().top - document.getElementById("page").getBoundingClientRect().top); check(gap >= -1, `the account's name stays in view while its games scroll, got ${gap}`);
    const big = await open({ change: s => { s.storeLibrary = Array.from({ length: 1500 }, (_, i) => ({ shop: "epic", id: "b" + i, title: "Game " + i, image: "", minutes: 0, added: 0 })); } });
    await go(big, "stores"); await big.click("[data-act=storesTab][data-arg=library]"); const slow = await big.context().newCDPSession(big); await slow.send("Emulation.setCPUThrottlingRate", { rate: 6 });
    await fold(big, "lib:epic"); await big.evaluate(() => { within("lib-epic", () => { ui.shown = 2000; }); render(); document.body.offsetHeight; });
    const cost = await big.evaluate(`(${weigh})(render)`); console.log(`1500 games on screen, CPU 6x slower: update ${cost.ms} ms (${cost.times}x the reference)`);
    check(cost.times < 1.2, `updating 1500 games took ${cost.times} times the reference`);
    await page.fill("[data-input=query]", "witcher"); check(String(await page.locator("#page .fold h2").allInnerTexts()) === "conta_gog,Conta Teste" && await page.locator(".fold .inside").count() === 2, "search opens the accounts that have it and hides the others");
    const signedOut = s => { for (const shop of s.stores.shops) { Object.assign(shop, { loggedIn: false, user: "", games: 0, nextCheck: 0, checkedAt: 0 }); shop.offers.forEach(o => o.state !== "upcoming" && (o.state = "free")); } s.storeLibrary = []; };
    const half = await open({ native: true, change: s => { Object.assign(s.stores.shops[1], { loggedIn: false, user: "", games: 0, offers: [] }); } });
    await go(half, "stores"); await half.click("[data-act=chooseService]"); check(String(await half.locator("#sheet [data-act=addAccount]").evaluateAll(x => x.map(e => e.dataset.arg))) === "epic,gog", "one button, then the store"); await shot(half, "stores-add"); await half.click("#sheet [data-act=sheet]"); await half.evaluate(() => document.getElementById("page").scrollTop = 1e6); await shot(half, "stores-one");
    const out = await open({ native: true, change: signedOut });
    const before = calls.length; await out.evaluate(() => App.open("stores")); await out.waitForSelector("[data-act=chooseService]"); await shot(out, "stores-login");
    await called(m => m === "stores.refresh", "opening the tab looks for free games", before);
    await out.evaluate(() => { window.stores = []; window.Native.openStore = (...a) => stores.push(a.join()); }); await out.click("[data-act=chooseService]"); await out.click("#sheet [data-act=addAccount][data-arg=gog]"); await out.waitForFunction(() => stores.length);
    check(await out.evaluate(() => stores.join("|")) === "gog,", "sign in opens the store's own page");
  },
  async () => {
    const page = await open({ change: s => { s.settings.language = "pt-BR"; } }), open1 = () => page.locator('[data-act=fold][data-arg^="game:valorant|"]').first(), arrowOf = () => page.locator('[data-key="fold-game:valorant"] > .row .arrow svg');
    await go(page, "games");
    const arrow = () => arrowOf().innerHTML(), closed = await arrow();
    check(closed.includes("M6 15l6-6 6 6"), "a closed game shows an arrow up"); check(await page.locator(".fold .inside").count() === 0, "games start closed");
    await open1().click(); check((await arrow()).includes("M6 9l6 6 6-6"), "an open game shows an arrow down");
    await called(m => m === "valorant.refresh", "opening the game reads what is old"); await shot(page, "valorant-shop");
    await page.evaluate(() => { document.getElementById("page").scrollTop = 430; }); await shot(page, "valorant-scrolled"); await page.evaluate(() => { document.getElementById("page").scrollTop = 0; });
    await page.locator("[data-act=wish]").nth(1).click(); await called((m, a) => m === "valorant.wish" && a.id === "s5" && a.on, "the heart wishes a skin");
    await page.locator("[data-act=skin]").first().click(); await page.waitForSelector("#sheet .looks"); await shot(page, "valorant-skin"); await page.click("#sheet [data-act=sheet]");
    await page.click("[data-act=bundle]"); check(await page.locator(".skin").count() === 10, "a bundle shows its items");
    await page.click("[data-act=share][data-arg=shop]"); await page.waitForSelector(".sharecard"); await shot(page, "share-shop"); check(await page.evaluate(() => { const r = document.querySelector(".sharecard").getBoundingClientRect(); return r.top >= 0 && r.bottom <= innerHeight; }), "the card fits the screen, or its picture would be cut"); check((await page.locator(".sharecard").innerText()).includes("Coelho Noturno#BR1"), "signed"); await page.locator("#sheet [data-change=shareName]").click({ force: true }); check(!(await page.locator(".sharecard").innerText()).includes("Coelho"), "without the name on request"); await page.locator("#sheet [data-change=shareName]").click({ force: true });
    await page.evaluate(() => { engine.native = { share: (...a) => { window.sent = a; } }; }); await page.click("[data-act=sendCard]"); await page.waitForFunction(() => window.sent); check(await page.evaluate(() => { engine.native = undefined; return sent.length === 4 && sent[2] > 300 && sent[3] > 300; }), "the phone gets the card's place"); await page.click("#sheet [data-act=sheet]");
    await page.click("[data-act=past]"); await page.waitForSelector("[data-act=pastBy]"); await page.fill("[data-input=query]", "oni"); check((await page.locator(".inside").last().innerText()).match(/Phantom Oni/g).length > 5 && !(await page.locator(".inside").last().innerText()).includes("Sheriff Íon"), "past shops can be searched"); await page.click("[data-act=pastBy][data-arg=skins]"); check((await page.locator(".inside").last().innerText()).includes("19×"), "how often a skin came"); await page.fill("[data-input=query]", ""); await shot(page, "valorant-past"); await page.click("[data-act=pastBy][data-arg=weeks]"); check((await page.locator(".inside").last().innerText()).includes("Tá Tranquilo"), "accessories by week"); check(await page.evaluate(() => App.back()) && await page.locator("[data-act=pastBy]").count() === 0, "back leaves the past shops");
    await page.click("[data-act=valTab][data-arg=gear]"); await called((m, a) => m === "valorant.refresh" && a.gear, "the loadout is read when its tab opens"); await page.waitForSelector(".wheel"); await shot(page, "valorant-gear");
    await page.click("[data-act=gear][data-arg=w5]"); await page.waitForSelector("#sheet .mini"); check(await page.locator("#sheet [data-act=equip]").isDisabled(), "nothing to equip before choosing"); await shot(page, "valorant-gun");
    await page.click("#sheet [data-act=gearSkin][data-arg=s0]"); check(await page.locator("#sheet .looks button:disabled").count() === 1, "a color that isn't owned can't be chosen"); check((await page.locator("#sheet .chip.on").innerText()).startsWith("3"), "a skin starts at its best owned level"); await page.click("#sheet [data-act=gearChroma][data-arg=s0-c1]");
    await page.click("#sheet [data-act=gearBuddies]"); await page.waitForSelector("#sheet [data-act=gearBuddy]"); await page.fill("#sheet input", "onda"); check(await page.locator("#sheet .mini").count() === 1, "buddies can be searched"); await page.fill("#sheet input", ""); await shot(page, "valorant-buddies"); await page.click("#sheet .mini[data-arg=k5]");
    await page.click("#sheet [data-act=equip]"); await called((m, a) => m === "valorant.equip" && a.weapon === "w5" && a.skin === "s0" && a.level === "s0-l3" && a.chroma === "s0-c1" && a.buddy === "k5", "skin, level, color and buddy go together"); await page.waitForSelector("#sheet", { state: "hidden" });
    await page.click("[data-act=gear][data-arg='expression|1']"); await page.waitForSelector("#sheet .mini"); await page.click("#sheet .mini[data-arg=e7]"); await shot(page, "valorant-spray"); await page.click("#sheet [data-act=equip]"); await called((m, a) => m === "valorant.equip" && a.slot === 1 && a.item === "e7", "an expression goes to its place in the wheel"); await page.waitForSelector("#sheet", { state: "hidden" });
    await page.click("[data-act=gear][data-arg=title]"); await page.waitForSelector("#sheet .mini"); await page.click("#sheet [data-act=gearAll]"); await page.waitForSelector("#sheet .mini.lacks"); await shot(page, "valorant-title"); await page.locator("#sheet .mini.lacks").first().click(); await called((m, a) => m === "valorant.wish" && a.id === "none1", "what is missing can only be wished for"); check(await page.locator("#sheet [data-act=equip]").isDisabled(), "and never worn"); await page.click("#sheet .icon-btn[data-act=sheet]");
    await page.click("[data-act=preset][data-arg=p2]"); await shot(page, "valorant-preset"); await page.click("#sheet [data-act=usePreset]"); await called((m, a) => m === "valorant.usePreset" && a.id === "p2", "a preset is worn"); await page.waitForSelector("#sheet", { state: "hidden" });
    await page.click("[data-act=preset]:not([data-arg])"); await page.fill("#sheet [name=label]", "Novo"); await page.click("#sheet form .btn"); await called((m, a) => m === "valorant.savePreset" && a.name === "Novo" && !a.id, "what is worn is kept as a preset"); await page.waitForSelector("#sheet", { state: "hidden" });
    await page.click("[data-act=aim]"); await page.waitForSelector(".aims .sky"); await shot(page, "valorant-aim"); const codeOf = () => page.locator("code").innerText();
    check(await codeOf() === "0;P;c;5;h;0;d;1;0b;0;1b;0", "opens the first saved crosshair"); await page.click("[data-act=aimColor][data-arg='7']"); await page.locator("[data-aim='P|z']").fill("4"); check(await codeOf() === "0;P;c;7;h;0;d;1;z;4;0b;0;1b;0", "color and size go into the code: " + await codeOf());
    await page.click("[data-act=aimAt][data-arg=S]"); await page.locator("[data-aim='S|s']").fill("2"); check((await codeOf()) === "0;s;1;P;c;7;h;0;d;1;z;4;0b;0;1b;0;S;s;2", "the sniper's dot needs the advanced options: " + await codeOf());
    await page.click("[data-act=sheet][data-arg=aim]"); await page.fill("#sheet [name=label]", "0;P;nonsense"); await page.click("#sheet form .btn"); check(await page.locator("#sheet form").count() === 1, "a wrong code is refused"); await page.fill("#sheet [name=label]", "0;P;c;8;u;ff00b4;x;9;0l;5"); await page.click("#sheet form .btn"); await page.waitForSelector("#sheet", { state: "hidden" }); check(await codeOf() === "0;P;c;8;u;FF00B4FF;0l;5;x;9", "a pasted code comes back whole, with keys we don't know: " + await codeOf());
    // two colors: the outline's goes only to the game
    await page.click("[data-act=aimAt][data-arg=P]"); await page.locator("[data-act=aimLine][data-arg=FF0000]").click().catch(async () => { await page.locator("[data-change=aimSet][data-arg='P|h']").check({ force: true }); await page.locator("[data-act=aimLine][data-arg=FF0000]").click(); });
    check(await page.locator(".aims .sky path[fill='#FF0000']").count() > 0 && !(await codeOf()).includes("FF0000"), "the outline has its own color, and the code doesn't have it"); await shot(page, "valorant-aim-two");
    await page.click("[data-act=aimGame]"); await page.waitForSelector("[data-act=aimAllow]"); check(!calls.some(([m]) => m === "valorant.aims"), "nothing is asked before the owner allows it"); await shot(page, "valorant-aim-allow"); await page.click("[data-act=aimAllow]"); await called((m, a) => m === "settings.set" && a.valorant?.aim === true, "allowed for this account");
    await page.waitForSelector("[data-act=aimPlace]"); check(await page.locator("[data-act=aimPlace]").count() === 15 && await page.locator("#sheet form .btn").isDisabled(), "with 15 there is no room: one has to be chosen"); await page.click("[data-act=aimPlace][data-arg='1']"); await page.locator("#sheet .scroll").evaluate(e => { e.scrollTop = 0; }); await shot(page, "valorant-aim-send");
    check((await page.locator("#sheet").innerText()).includes("diferente de como"), "says when the game shows something else"); await page.click("[data-act=aimWear]"); await called((m, a) => m === "valorant.wearAim" && a.at === 1 && a.was === "Ranqueada", "a crosshair of the game is put in use");
    await page.click("#sheet form .btn"); await called((m, a) => m === "valorant.sendAim" && a.at === 1 && a.was === "Ranqueada" && a.name === "Ranqueada" && a.aim.k.P === "FF0000" && a.aim.P["0l"] === 5 && a.aim.P["1o"] === 10, "every value goes, with both colors"); await page.waitForSelector("[data-act=aimUndo]"); check((await page.locator("#sheet").innerText()).includes("Guardando “Duas cores”") && (await page.locator("#sheet").innerText()).includes("O jogo gravou"), "says that it is being kept while the game is open, and who saved last"); await page.locator("#sheet .scroll").evaluate(e => { e.scrollTop = 0; }); await shot(page, "valorant-aim-wait"); await page.click("#sheet [data-act=aimStop]"); await called(m => m === "valorant.stopAim", "the watch can be stopped"); await page.click("[data-act=aimUndo]"); await called(m => m === "valorant.undoAim", "a change can be undone");
    await page.click("[data-act=aimPlace][data-arg='1']"); await page.click("[data-act=aimEdit]"); check(await codeOf() === "0;P;c;1;t;2;o;1" && await page.locator(".aims .sky path[fill='#FF0000']").count() > 0, "a crosshair of the game opens in the editor: " + await codeOf());
    check(await page.evaluate(() => { const a = Aim.parse("0;s;1;p;0;P;c;8;u;12AB34FF;0l;5;A;c;3;S;s;2;c;8;t;00FF7FFF"); a.k.P = "FF00B4"; return Aim.same(Aim.from(Aim.full(a)), a); }), "a crosshair goes and comes back whole"); await page.evaluate(() => { ui; within("valorant", () => { ui.aim = Aim.parse("0;P;c;8;u;FF00B4FF;0l;5;x;9"); }); render(); });
    await page.click("[data-act=sheet][data-arg=aimSave]"); await page.fill("#sheet [name=label]", "Rosa"); await page.click("#sheet form .btn"); await called((m, a) => m === "settings.set" && a.crosshairs && a.crosshairs[0].name === "Rosa" && a.crosshairs.length === 3, "a crosshair is kept"); check(await page.evaluate(() => App.back()) && await page.locator(".aims .sky").count() === 0, "back leaves the crosshair");
    check(await page.evaluate(() => { const p = placed([["A Site Long", .5, .5], ["B Site Long", .5, .505], ["C", .5, .51], ["Far", .9, .5]]); return p.length === 4 && p.filter(x => x[0] !== "Far").every((x, i, all) => !i || x[2] - all[i - 1][2] > .04) && p.find(x => x[0] === "Far")[2] === .5; }), "names on a map don't cover one another"); check(await page.evaluate(() => t("game_n", 1) === "1 jogo" && t("game_n", 2) === "2 jogos"), "one is singular");
    check(await page.evaluate(() => ["0", "0;P;c;5;h;0;0l;4;0o;2;0a;1;0f;0;1b;0", "0;s;1;p;0;P;c;1;A;c;5;0l;3;S;d;0"].every(c => Aim.code(Aim.parse(c)) === c) && ["", "1;P", "0;P;c", "0;P;c;<b>", "0;P;u;zzzzzz"].every(c => Aim.parse(c) === null)), "codes come out as they went in");
    await page.click("[data-act=shuffleSheet]"); await page.click("[data-act=shuffleTier][data-arg=t4]"); await shot(page, "valorant-shuffle"); await page.click("[data-act=gearShuffle]"); await called((m, a) => m === "valorant.shuffle" && a.tiers.length === 1 && a.tiers[0] === "t4", "skins of a rarity are shuffled"); await page.click("[data-act=gearUndo]"); await called(m => m === "valorant.undo", "the last change is undone");
    await page.click("[data-act=valTab][data-arg=career]"); await page.waitForSelector("[data-act=valQueue]"); await shot(page, "valorant-career"); await page.setViewportSize({ width: 390, height: 2600 }); await shot(page, "valorant-career-all"); await page.setViewportSize({ width: 390, height: 844 });
    await page.click("[data-act=live]"); await called((m, a) => m === "valorant.live" && a.on === true, "the engine looks at the game while its screen is open"); await page.waitForSelector("[data-since]"); await shot(page, "valorant-party");
    await page.click("[data-act=party][data-arg='search|false']"); await called((m, a) => m === "valorant.party" && a.what === "search" && a.value === "false", "cancels the search");
    await page.fill("form[data-submit=partyInvite] input", "Alguém#BR1"); await page.click("form[data-submit=partyInvite] button"); await called((m, a) => m === "valorant.party" && a.what === "invite" && a.value === "Alguém#BR1", "invites by name");
    const calm = await page.evaluate(() => JSON.parse(JSON.stringify(S.valorant)));
    for (const started of [false, true]) { await page.evaluate(live => App.push("valorant", { ...S.valorant, live }), sampleState.lobby(started)); await page.waitForSelector(`[data-act=liveWho] >> nth=${started ? 9 : 4}`); await shot(page, started ? "valorant-match-live" : "valorant-select"); }
    check((await page.locator("[data-act=liveWho]").nth(2).innerText()).includes("Sova") && await page.locator("[data-act=liveWho] .off").count() === 1, "hidden players show the agent, and a wished skin has a heart");
    await page.locator("[data-act=liveWho]").nth(7).click(); await page.waitForSelector("#sheet .mini.on"); await shot(page, "valorant-live-player"); await page.click("#sheet [data-act=sheet]");
    await page.locator("[data-act=mapSheet]").first().click(); await page.locator("#sheet [data-act=mapPreset]").nth(1).click(); await called((m, a) => m === "valorant.mapPreset" && a.map === "/Game/Maps/Ascent" && a.preset, "a preset for a map");
    await page.click("[data-act=closeLive]"); await called((m, a) => m === "valorant.live" && a.on === false, "and stops looking when it closes"); await page.evaluate(v => App.push("valorant", v), calm);
    await page.click("[data-act=friends]"); await called((m, a) => m === "valorant.friends" && a.on === true, "connects to the chat while the friends are on screen"); await page.waitForSelector("[data-act=talk]"); await shot(page, "valorant-friends");
    await page.locator("[data-act=friend][data-arg='accept|a1']").click(); await called((m, a) => m === "valorant.friend" && a.what === "accept" && a.id === "a1", "accepts a request");
    await page.locator("[data-act=talk]").nth(2).click(); await called((m, a) => m === "valorant.friend" && a.what === "talk" && a.id === "f2", "opens a conversation");
    await page.evaluate(() => App.push("valorant", { ...S.valorant, friends: { ...S.valorant.friends, talk: { id: "f2", lines: [{ id: "1", mine: false, text: "Bora <b>uma</b>?", at: Date.now() - 6e5 }, { id: "2", mine: true, text: "Já entro", at: Date.now() - 3e5 }] } } })); await page.waitForSelector(".talk .mine");
    check((await page.locator(".talk").innerText()).includes("<b>uma</b>"), "messages are text, never markup"); await page.fill("form[data-submit=friendSend] input", "2 min"); await shot(page, "valorant-talk"); await page.click("form[data-submit=friendSend] button"); await called((m, a) => m === "valorant.friend" && a.what === "send" && a.text === "2 min", "sends a message");
    await page.click("[data-act=friendInvite]"); await called((m, a) => m === "valorant.party" && a.what === "invite" && a.value === "Vento#BR1", "invites a friend"); await page.click("[data-act=bell]"); await called((m, a) => m === "valorant.bell" && a.id === "f2" && a.on, "tells when a friend comes online");
    await page.evaluate(v => App.push("valorant", v), calm); check(await page.evaluate(() => App.back()) && await page.locator("[data-act=friends]").count() === 1, "back closes the friends"); await called((m, a) => m === "valorant.friends" && a.on === false, "and hangs up");
    await page.locator("[data-act=mail]").first().click(); await page.waitForSelector("#sheet [data-act=deleteMail]"); await shot(page, "valorant-mail"); await page.click("#sheet [data-act=deleteMail]"); await called((m, a) => m === "valorant.deleteMail" && a.id === "l1", "a message is deleted on request"); await page.click("#sheet [data-act=sheet]");
    await page.click("[data-act=board]"); await page.waitForSelector("[data-act=boardMore]"); check((await page.locator("#page").innerText()).includes("Nome oculto") && await page.locator("[data-act=profile]:disabled").count() > 5, "who hides the name stays hidden"); await shot(page, "valorant-board"); await page.click("[data-act=boardMore]"); await called((m, a) => m === "valorant.leaderboard" && a.from === 100, "a hundred more"); await page.locator("[data-act=profile]:enabled").first().click(); await page.waitForSelector(".tagline >> text=#BR"); await page.waitForSelector(".acts"); await shot(page, "valorant-profile"); check(await page.evaluate(() => App.back()) && await page.locator("[data-act=boardMore]").count() === 1, "back from a player to the list"); check(await page.evaluate(() => App.back()) && await page.locator("[data-act=valQueue]").count() > 0, "and to the career");
    await page.click("[data-act=valQueue][data-arg=swiftplay]"); await called((m, a) => m === "valorant.stats" && a.queue === "swiftplay", "one mode only"); await page.waitForFunction(() => document.querySelectorAll(".match").length === 1); await page.click("[data-act=valQueue][data-arg='']"); await page.waitForFunction(() => document.querySelectorAll(".match").length === 7);
    await page.click("[data-act=valAll][data-arg=agents]"); check((await page.locator("#page").innerText()).includes("Reyna"), "every agent on request"); await page.click("[data-act=valOlder]"); await called(m => m === "valorant.older", "older matches on request");
    await page.locator("[data-act=match]").first().click(); await page.waitForSelector(".score"); await shot(page, "valorant-match");
    await page.click("[data-act=matchTab][data-arg=rounds]"); await page.waitForSelector(".minimap"); check(await page.locator(".minimap .dot").count() === 10, "everybody on the map"); await page.click("[data-act=round][data-arg='3']"); await page.click("[data-act=step][data-arg='1']"); check(await page.locator(".minimap .dot").count() === 9 && await page.locator(".minimap .fell").count() === 1, "who died stays as a mark"); await page.setViewportSize({ width: 390, height: 1500 }); await shot(page, "valorant-round"); await page.setViewportSize({ width: 390, height: 844 });
    await page.click("[data-act=playRound]"); await page.waitForFunction(() => document.querySelectorAll(".event.on").length && [...document.querySelectorAll(".event")].findIndex(e => e.classList.contains("on")) === 3 && document.querySelector("[data-act=playRound]").innerText.includes("Ver")); await page.click("[data-act=matchTab][data-arg=duels]"); await shot(page, "valorant-duels");
     check(await page.evaluate(() => App.back()) && await page.locator("[data-act=match]").count() === 5 && await page.locator(".match").count() === 7, "back leaves the match");
    await page.click("[data-act=valTab][data-arg=pass]"); await shot(page, "valorant-pass");
    await page.click("[data-act=valTab][data-arg=skins]"); await page.waitForSelector(".skins .skin"); await shot(page, "valorant-skins");
    for (const kind of ["agent", "gun", "map", "rank"]) { await page.click(`[data-act=valKind][data-arg=${kind}]`); if (kind === "rank") { await page.waitForSelector(".minis"); continue; } await page.waitForSelector("[data-act=guide]"); await page.locator("[data-act=guide]").first().click(); await shot(page, "guide-" + kind); await page.click("#sheet [data-act=sheet]"); }
    await page.click("[data-act=valKind][data-arg=buddy]"); await page.waitForSelector(".skins .skin"); await page.locator(".skins [data-act=wish]").first().click(); await called((m, a) => m === "valorant.wish" && a.id === "buddy0" && a.on, "buddies can be wished too"); await shot(page, "valorant-things"); await page.click("[data-act=valOnly][data-arg=wished]"); check(await page.locator(".skins .skin").count() === 1, "the wished buddy only"); await page.click("[data-act=valKind][data-arg=skin]"); await page.waitForSelector("[data-act=valWeapon]");
    await page.click("[data-act=valOnly][data-arg=wished]"); check(await page.locator(".skins .skin").count() === 3, "wished skins only, the new one too");
    await page.click("[data-act=valOnly][data-arg='']"); await page.click("[data-act=valWeapon][data-arg=Vandal]"); check(await page.locator(".skins .skin").count() === 2, "one weapon only");
    await page.click("[data-act=valTab][data-arg=pass]"); await fold(page, "game:dst"); await page.setViewportSize({ width: 390, height: 2100 }); await shot(page, "games-both");
    check(await page.evaluate(() => { const [a, b] = document.querySelectorAll("#page > .fold.open"); return a.querySelector(".inside").getBoundingClientRect().bottom <= a.getBoundingClientRect().bottom && a.getBoundingClientRect().bottom < b.getBoundingClientRect().top && getComputedStyle(a).backgroundColor !== getComputedStyle(b).backgroundColor; }), "two open games are two boxes, each in its color");
    await fold(page, "game:dst"); await page.setViewportSize({ width: 390, height: 844 });
    await open1().click(); check(await page.locator(".fold .inside").count() === 0, "it closes again");
    await go(page, "twitch"); await page.click("[data-arg=campaigns]"); for (let i = 0; i < 2; i++) await page.locator("[data-act=openCampaign]").first().click();
    await go(page, "games"); check(await page.locator("#page > .fold").count() === 2, "games still open after a Twitch campaign was opened and closed");
    const out = await open({ native: true, change: s => { s.valorant = { ...s.valorant, loggedIn: false, shop: null, rank: null, matches: [], pass: null, owned: [], days: 0 }; } });
    await out.evaluate(() => { window.stores = []; window.Native.openStore = (...a) => stores.push(a.join()); App.open("valorant"); }); await out.waitForSelector("[data-act=valorantLogin]"); await shot(out, "valorant-login");
    await out.click(".inside [data-act=valorantLogin]"); check(await out.evaluate(() => stores.join()) === "valorant,", "sign in opens Riot's page");
  },
  async () => {
    const page = await open({ change: s => { s.settings.language = "pt-BR"; sampleState.family(s); } }); let from;
    const tall = h => page.setViewportSize({ width: 390, height: h }), since = () => { from = calls.length; };
    await tall(2500); await shot(page, "family-home");
    check(await inside(page, "home:twitch").locator(".list > div").count() === 2, "home: a platform opens to its accounts");
    since(); await page.locator('#page [data-acc="twitch@2"] .switch input').click({ force: true }); await called((m, a) => m === "settings.set" && a.account === "2" && "enabled" in a.twitch, "a switch on the home screen is that account's own", from);
    since(); await page.locator('#page [data-acc="twitch"] .switch input').click({ force: true }); await called((m, a) => m === "settings.set" && !a.account && a.twitch, "and the first account's needs no number", from);
    check((await inside(page, "home:valorant").innerText()).match(/Coelho Noturno[^]*Mana/), "home: each VALORANT account on its own");
    since(); for (const id of ["twitch", "steam", "dst", "valorant", "epic", "gog"]) await fold(page, "home:" + id); await called((m, a) => m === "ui.open" && a.key === "home:gog" && a.on === false, "what is closed stays closed next time", from);
    check(await page.locator(".services .inside").count() === 0, "home: everything closes"); await tall(844); await shot(page, "family-home-closed");

    await go(page, "twitch"); check(await page.locator("#page > .fold").count() === 2 && await page.locator("#page > .fold.open").count() === 0, "Twitch: a closed drop-down per account"); await shot(page, "family-twitch");
    await fold(page, "twitch:"); await fold(page, "twitch:2"); const second = inside(page, "twitch:2"), first = inside(page, "twitch:");
    await second.locator("[data-act=twitchTab][data-arg=campaigns]").click(); check(await first.locator("[data-act=twitchTab].on").getAttribute("data-arg") === "now", "each open account is on its own tab"); await tall(1700); await shot(page, "family-twitch-open");
    check(await second.locator("article").count() <= 2, "with its own campaigns"); since(); await second.locator("[data-act=pauseCampaign]").first().click(); await called((m, a) => m === "twitch.pause" && a.account === "2", "and its buttons act on it", from);
    await second.locator("input[type=search]").fill("zzz"); check(await second.locator("article").count() === 0, "a search is only of its own account");

    await go(page, "steam"); await fold(page, "steam:2"); await shot(page, "family-steam");
    const steam = inside(page, "steam:2"); await steam.locator("[data-arg=achievements]").click(); await steam.locator("[data-act=achievements]").first().click(); await steam.locator("[data-act=pick]").first().waitFor(); check(await page.evaluate(() => App.back()) && await steam.locator("[data-act=achievements]").count() > 0, "back leaves the achievements, not the page");

    await go(page, "stores"); await tall(1500); await shot(page, "family-stores"); check((await page.locator("#page").innerText()).includes("mana@example.com"), "stores: accounts show their e-mail"); check(await page.locator("#page [data-act=chooseService]").count() === 1 && await page.locator("#page [data-act=addAccount]").count() === 0, "stores: one button to add an account");
    await page.click("[data-act=storesTab][data-arg=library]"); await fold(page, "lib:epic@2"); check(await inside(page, "lib:epic@2").locator(".list > .row").count() === 2, "library: each account has its own games"); await shot(page, "family-library");

    await go(page, "games"); await fold(page, "game:valorant"); await fold(page, "game:dst"); check(await inside(page, "game:valorant").locator("> .fold").count() === 2 && await inside(page, "game:dst").locator("> .fold").count() === 2, "games: a drop-down per account inside each game"); await tall(1000); await shot(page, "family-games");
    await fold(page, "valorant:"); await fold(page, "valorant:2"); await fold(page, "dst:"); await tall(3600); await shot(page, "family-games-open"); const mana = inside(page, "valorant:2"), coelho = inside(page, "valorant:");
    await coelho.locator("[data-act=wish]").nth(1).click(); check(await page.evaluate(() => ALL["valorant@2"].wishlist.includes("s5") && ALL.valorant.wishlist.includes("s5")), "one wish list for every account");
    await mana.locator("[data-act=valTab][data-arg=career]").click(); check(await coelho.locator("[data-act=valTab].on").getAttribute("data-arg") === "shop", "each VALORANT account is on its own tab"); await mana.locator("[data-act=valTab][data-arg=shop]").click();
    since(); await mana.locator("[data-act=wantBuy]").first().click(); check(await page.locator("#sheet [data-act=buy]").isDisabled() && (await page.locator("#sheet").innerText()).includes("Mana#SIS"), "not enough balance: no button to press");
    await page.click("#sheet [data-act=sheet]"); await tall(844); await coelho.locator("[data-act=wantBuy]").first().click(); await page.waitForSelector("#sheet [data-act=buy]"); await shot(page, "buy");
    check(!calls.slice(from).some(([m]) => m === "valorant.buy"), "nothing is bought before the last button");
    await page.locator("[data-act=buy]").click(); await called((m, a) => m === "valorant.buy" && a.cost > 0 && a.item && a.currency && !a.account, "buys on the account shown, at the price shown", from);

    await go(page, "settings"); await tall(1900); await fold(page, "set:2"); await shot(page, "family-settings");
    since(); await inside(page, "set:2").locator("[data-act=mode][data-arg=ENDING_SOONEST]").click(); await called((m, a) => m === "settings.set" && a.account === "2" && a.twitch.priorityMode, "settings: each Twitch account its own", from);
    await page.click('[data-act=editAccount][data-arg="twitch@2"]'); await shot(page, "family-account"); await page.fill("#sheet input", "Mana"); await page.click("#sheet .btn.primary"); await called((m, a) => m === "account.name" && a.account === "2" && a.name === "Mana", "nicknames");
    await page.click("[data-act=chooseService]"); await shot(page, "family-add"); await page.click("#sheet [data-act=addAccount][data-arg=steam]"); await page.waitForSelector("form[data-submit=password]"); check(await page.locator("#page h1").innerText() === "Adicionar conta", "a new Steam account signs in on its own form"); await shot(page, "family-steam-add");
    since(); await page.fill("[name=account]", "a"); await page.fill("[name=password]", "b"); await page.click("form[data-submit=password] button"); await called((m, a) => m === "steam.password" && a.account === "3" && a.user === "a", "the password goes to the new account's place", from);
    page.on("dialog", d => d.accept()); await go(page, "settings"); await page.click('[data-act=editAccount][data-arg="epic@2"]'); await page.click("#sheet [data-act=removeAccount]"); await called((m, a) => m === "account.remove" && a.service === "epic" && a.account === "2", "signs one account out");

    const phone = await open({ native: true, change: sampleState.family }); await phone.evaluate(() => { window.went = []; window.Native.openStore = (...a) => went.push(a.join()); window.Native.twitchLogin = (...a) => went.push(a[1]); App.open("valorant@2"); });
    await phone.waitForSelector(".vcard"); check(await inside(phone, "valorant:2").count() === 1 && await inside(phone, "valorant:").count() === 0, "a notification opens its own account");
    await go(phone, "stores"); await phone.click("[data-act=chooseService]"); await phone.click("#sheet [data-act=addAccount][data-arg=gog]"); await phone.waitForFunction(() => went.length); check(await phone.evaluate(() => went[0]) === "gog@3,", "a new store account signs in apart: " + await phone.evaluate(() => went[0]));
    const jailed = await open({ change: s => { sampleState.family(s); s.settings.language = "pt-BR"; s["valorant@2"].penalties = [{ id: "b", kind: "queue", why: "Queue dodge", ends: Date.now() + 26 * 3600e3, permanent: false, games: 0, queues: ["competitive", "swiftplay"], blocks: true, since: Date.now() }, { id: "pr", kind: "premier", why: "", ends: Date.now() + 90 * 3600e3, permanent: false, games: 0, queues: ["premier"], blocks: false, since: Date.now() }, { id: "w", kind: "warning", why: "", ends: 0, permanent: false, games: 0, queues: [], blocks: false, since: Date.now() }]; } });
    check((await inside(jailed, "home:valorant").innerText()).includes("Não pode jogar: Competitivo, Frenético"), "home: an account that can't play says so, and what"); await go(jailed, "games"); await fold(jailed, "game:valorant"); await fold(jailed, "game:dst"); await fold(jailed, "valorant:2"); check(await inside(jailed, "valorant:2").locator(".alarm").count() === 1 && (await inside(jailed, "valorant:2").innerText()).includes("Fora do Premier"), "the penalty is on top of its account; Premier alone is no alarm"); await shot(jailed, "family-penalty");
    const old = await open({ native: true, change: s => { sampleState.family(s); s["twitch@2"] = { ...s["twitch@2"], loggedIn: false, running: false, drops: [], channel: null, status: { code: "login", arg: "" } }; } }); await old.evaluate(() => { window.went = []; window.Native.twitchLogin = (...a) => went.push(a[1]); });
    await go(old, "twitch"); await fold(old, "twitch:2"); await shot(old, "family-expired"); await inside(old, "twitch:2").locator("[data-act=twitchLogin]").click(); await old.waitForFunction(() => went.length); check(await old.evaluate(() => went[0]) === "2", "an account whose session ended signs in again in its own place");
  },
  async () => {
    const page = await open(); let refused = 0; // the network isn't up yet when the app opens
    await page.route(/media\.valorant-api\.com/, r => refused++ < 6 ? r.abort() : r.fulfill({ contentType: "image/svg+xml", body: '<svg xmlns="http://www.w3.org/2000/svg" width="9" height="9"/>' }));
    await page.reload(); await page.waitForSelector(".today img"); await page.waitForFunction(() => [...document.querySelectorAll(".today img")].every(i => i.naturalWidth && !("failed" in i.dataset)), null, { timeout: 9000 }).catch(() => failures.push("pictures that failed at first never come back"));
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
    const small = await open({ width: 320, height: 600 }); await shot(small, "small-home"); await go(small, "steam"); await shot(small, "small-steam"); await go(small, "settings"); await shot(small, "small-settings"); await go(small, "games"); await fold(small, "game:valorant"); await shot(small, "small-valorant"); await fold(small, "game:valorant"); await fold(small, "game:dst"); await shot(small, "small-dst");
  },
];
await Promise.all(jobs.map(j => j().catch(e => failures.push(e.message.split("\n").slice(0, 3).join(" ")))));
await browser.close();
console.log(failures.length ? "FAILED\n- " + failures.join("\n- ") : `UI ok, screenshots in ${OUT}`);
process.exit(failures.length ? 1 : 0);
