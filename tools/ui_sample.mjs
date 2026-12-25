// Sample engine state for tools/ui_test.mjs. Same shape as MinerApp.snapshot(): SnapshotShapeTest
// (core) compares the keys, so a renamed field fails there instead of on the phone.
const H = 3600e3, now = Date.now();
const steamImg = id => `https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/${id}/header.jpg`;
const box = i => `https://static-cdn.jtvnw.net/ttv-boxart/${i}-144x192.jpg`;
const NAMES = ["Rust", "Escape from Tarkov", "Marvel Rivals", "World of Tanks", "Path of Exile 2", "Warframe", "Sea of Thieves", "Rocket League", "Black Desert", "Arc Raiders"];
const drop = (i, minutes, required, claimed = false) => ({ id: "d" + i, name: "Drop " + i, rewards: [{ name: ["Capacete da Expedição Polar", "Caixa Semanal", "Pintura Aurora", "Pacote de Recursos ×3"][i % 4], image: `https://static-cdn.jtvnw.net/twitch-quests-assets/${i}.png` }], minutes, required, progress: Math.min(1, minutes / required), claimed });

function campaign(i) {
  const state = i < 60 ? "active" : i < 120 ? "upcoming" : i < 160 ? "done" : "expired", game = i < NAMES.length ? NAMES[i] : "Jogo " + i;
  const drops = [0, 1, 2].map(k => drop(i * 3 + k, state === "done" ? 240 : k === 0 ? (i * 37) % 240 : 0, 240, state === "done"));
  return { id: "c" + i, name: `Campanha de inverno ${i}: recompensas da temporada`, game, image: box(i), linked: i % 3 !== 1, linkUrl: "https://example.com/link", startsAt: now - 30 * H + (state === "upcoming" ? 60 * H : 0), endsAt: now + (20 + i) * H, state, eligible: true, badge: i % 11 === 5, paused: i === 4, earning: i === 0 || i === 3, progress: drops.reduce((a, d) => a + d.progress, 0) / 3, claimed: state === "done" ? 3 : 0, channels: i % 4 === 2 ? ["canal_um", "canal_dois"] : [], channelCount: i % 4 === 2 ? 5 : 0, drops };
}
const channel = (i, watching = false) => ({ id: 700 + i, name: "Streamer" + i, login: "streamer" + i, game: NAMES[i % 3], viewers: 18432 - i * 311, title: "DROPS LIGADOS! Wipe novo, jogando com os inscritos até amanhecer", online: i < 28, acl: false, watching });
const game = (id, name, extra) => ({ id, name, image: steamImg(id), ...extra });
const offer = (i, title, price, start, end, state, detail = "") => ({ id: "ns:" + i, title, image: `https://cdn1.epicgames.com/o${i}.jpg`, price, url: "https://store.epicgames.com/en-US/p/x" + i, start: now + start * H, end: now + end * H, state, detail });
const GAMES = [[620, "Portal 2"], [413150, "Stardew Valley"], [367520, "Hollow Knight"], [250900, "The Binding of Isaac: Rebirth"], [391540, "Undertale"], [268910, "Cuphead"], [105600, "Terraria"], [292030, "The Witcher 3: Wild Hunt"], [322330, "Don't Starve Together"], [1145360, "Hades"], [588650, "Dead Cells"], [504230, "Celeste"]];

export function sampleState() {
  const drops = [{ ...drop(0, 143, 240), campaignId: "c0", campaign: "Campanha de inverno 0", game: "Rust", gameImage: box(0), endsAt: now + 20 * H }, { ...drop(1, 31, 120), campaignId: "c3", campaign: "Rust x Parceiros", game: "Rust", gameImage: box(0), endsAt: now + 50 * H }];
  return {
    app: { version: "2.0.0", metered: false, blockedByNetwork: false },
    settings: { language: "en", theme: "dark", notifications: true, wifiOnly: false, startOnBoot: false, twitch: { enabled: true, priority: ["Rust", "Arc Raiders"], exclude: ["World of Tanks"], priorityMode: "PRIORITY_ONLY", unlinked: false, badges: false, pausedCampaigns: ["c4"] }, steam: { cards: true, hours: false, strategy: "smart", hoursApps: [620, 105600, 1145360], customName: "", persona: "invisible", skipApps: [391540], sleepUntil: 0, queueMin: 3, queueMax: 12 }, dst: { enabled: true, autoOpen: true }, stores: {} },
    twitch: { running: true, loggedIn: true, user: "conta_teste", status: { code: "watching", arg: "Streamer0" }, channel: channel(0, true), drops, queue: ["Rust", "Arc Raiders", "Escape from Tarkov", "Warframe"], campaigns: 170, earnable: 12 },
    campaigns: Array.from({ length: 170 }, (_, i) => campaign(i)),
    channels: Array.from({ length: 30 }, (_, i) => channel(i, i === 0)),
    steam: {
      status: { code: "online", arg: "" }, loggedIn: true, online: true, user: { name: "Conta Teste", avatar: "https://avatars.steamstatic.com/x_medium.jpg", id: "1" }, qr: null, guard: null,
      playing: { kind: "cards", since: now - 1.3 * H, custom: "", apps: [game(367520, "Hollow Knight")] }, blockedBy: null, session: { seconds: 9240, cards: 2 },
      cards: { scanned: true, error: null, total: 17, nextCheck: now + 170e3, games: [[367520, "Hollow Knight", 3, 4.2, true], [250900, "The Binding of Isaac: Rebirth", 5, 1.1], [268910, "Cuphead", 4, 0.6], [588650, "Dead Cells", 4, 0], [391540, "Undertale", 1, 6.3, false, true]].map(([id, name, cards, hours, active = false, skip = false]) => game(id, name, { cards, hours, active, skip })) },
      hours: [game(620, "Portal 2"), game(105600, "Terraria"), game(1145360, "Hades")],
      queue: [{ app: 504230, game: "Celeste", id: "a1", name: "Até a próxima", icon: "https://cdn.cloudflare.steamstatic.com/a1.jpg" }, { app: 504230, game: "Celeste", id: "a2", name: "Um passo de cada vez", icon: "https://cdn.cloudflare.steamstatic.com/a2.jpg" }], nextUnlock: now + 412e3,
    },
    library: GAMES.map(([id, name], i) => game(id, name, { minutes: 4000 - i * 310, recent: 0 })),
    dst: { running: true, status: { code: "running", arg: "" }, timed: 5, limit: 8, official: true, canReadKlei: true, lastDaily: now - 20 * H, resetAt: now + 70 * H, ticks: 912, minutes: 5472, lastTick: now - 100e3, nextTick: now + 260e3, items: 412, gifts: [{ time: now - 2 * H, source: "timed", item: "Buttons Blue Sky" }, { time: now - 9 * H, source: "daily", item: "Buckled Shoes" }] },
    stores: { canClaim: true, shops: [{ id: "epic", loggedIn: true, user: "conta_epic", auto: true, busy: false, problem: null, checkedAt: now - 0.5 * H, nextCheck: now + 3.2 * H, games: 214, offers: [
      offer(1, "Hogwarts Legacy", "R$ 249,99", -20, 28, "claimed"), offer(2, "Ghostwire: Tokyo", "R$ 199,00", -20, 28, "needs_user", "captcha"), offer(3, "Jogo misterioso", "", 28, 52, "upcoming"), offer(4, "Cidades: Horizonte de Aço Edição Completa", "R$ 87,49", 52, 76, "upcoming")] }, { id: "gog", loggedIn: true, user: "conta_gog", auto: true, busy: false, problem: null, checkedAt: now - 0.5 * H, nextCheck: now + 5.1 * H, games: 4, offers: [offer(5, "Circle Empires", "$9.99", -5, 40, "claimed")] }] },
    storeLibrary: Array.from({ length: 214 }, (_, i) => ({ shop: "epic", id: "g" + i, title: ["Alan Wake", "Control", "Celeste", "Death Stranding", "Fallout 3: Game of the Year Edition", "Inside"][i % 6] + (i < 6 ? "" : " " + i), image: `https://cdn1.epicgames.com/g${i}.jpg`, minutes: i % 3 ? 0 : 340 * (i + 1), added: now - i * 170 * H })).concat(["Circle Empires", "The Witcher 3: Wild Hunt", "Ábaco Místico", "Beneath a Steel Sky"].map((title, i) => ({ shop: "gog", id: "7" + i, title, image: `https://images-1.gog.com/${i}_392.jpg`, minutes: 0, added: 0 }))),
    update: { supported: true, version: null, show: false, notes: [], size: 0, phase: "idle", percent: 0, problem: "" },
    history: { events: [{ time: now - 0.2 * H, service: "epic", kind: "game", title: "Hogwarts Legacy", detail: "R$ 249,99", image: "https://cdn1.epicgames.com/o1.jpg" }].concat([{ time: now - 0.4 * H, service: "steam", kind: "card", title: "Hollow Knight", detail: "", image: steamImg(367520) }, { time: now - 2 * H, service: "dst", kind: "gift", title: "Buttons Blue Sky", detail: "Don't Starve Together", image: "" }, { time: now - 5 * H, service: "twitch", kind: "drop", title: "Pintura Aurora", detail: "Rust", image: "https://static-cdn.jtvnw.net/twitch-quests-assets/2.png" }]), drops: 38, cards: 121, gifts: 14, achievements: 6, games: 9, seconds: 1843200, secondsByDay: { [new Date().toLocaleDateString("sv")]: 9240 } },
    log: [["12:01:07", "I", "twitch", "170 campaigns, 12 earnable"], ["12:01:09", "I", "twitch", "watching Streamer0"], ["12:03:40", "W", "steam", "logged off: ServiceUnavailable"]],
  };
}
sampleState.achievements = { app: 504230, name: "Celeste", achievements: Array.from({ length: 24 }, (_, i) => ({ id: "ach" + i, name: ["Primeiros passos", "Coração de cristal", "Cidade esquecida", "Montanha acima"][i % 4] + " " + (i + 1), description: i % 5 === 4 ? "" : "Conclua o capítulo sem usar o modo assistido.", icon: `https://cdn.cloudflare.steamstatic.com/i${i}.jpg`, hidden: i % 5 === 4, protected: i === 7, unlocked: i < 4, time: i < 4 ? now - i * 90 * H : 0, rarity: 71.4 / (i + 1) })) };
sampleState.qr = { url: "https://s.team/q/1/1", path: "21 " + Array.from({ length: 441 }, (_, i) => (i * 7 + (i >> 3)) % 3 ? "" : `M${i % 21} ${Math.floor(i / 21)}h1v1h-1z`).join("") };
sampleState.diagnose = { report: "…", checks: [{ name: "Twitch account", ok: true, detail: "valid" }, { name: "Steam cards", ok: true, detail: "17 drops left in 5 games, 2 past 2 h" }, { name: "Steam farming", ok: false, detail: "cards, but Steam doesn't show a game running" }, { name: "DST gifts", ok: null, detail: "game not in the library" }] };
