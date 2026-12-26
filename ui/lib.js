"use strict";
// Small rendering kit: escaped templates, in-place DOM patching and the bridge to the engine.

class Raw { constructor(s) { this.s = s; } toString() { return this.s; } }
const raw = s => new Raw(s);
const escapeHtml = s => String(s).replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

/** html`<b>${text}</b>` — every value is escaped unless it is itself html`` (or an array of them). */
function html(parts, ...values) {
  const show = v => v == null || v === false || v === true ? "" : v instanceof Raw ? v.s : Array.isArray(v) ? v.map(show).join("") : escapeHtml(v);
  return raw(parts.reduce((out, p, i) => out + show(values[i - 1]) + p));
}

/** Makes `node`'s children match `markup`, touching only what changed (keeps scroll, focus and images). */
function patch(node, markup) {
  const t = document.createElement("template");
  t.innerHTML = markup;
  morphChildren(node, t.content);
}
function morphChildren(from, to) {
  const keyed = new Map();
  for (const c of from.children) if (c.dataset.key) keyed.set(c.dataset.key, c);
  let cur = from.firstChild;
  for (const want of [...to.childNodes]) {
    const key = want.nodeType === 1 && want.dataset.key;
    let have = key ? keyed.get(key) : cur;
    if (key && have && have !== cur) from.insertBefore(have, cur);
    else if (!key && have && have.nodeType === 1 && have.dataset.key) have = null;
    if (have && have.nodeType === want.nodeType && have.nodeName === want.nodeName) {
      if (have === cur) cur = cur.nextSibling;
      if (want.nodeType === 1) morph(have, want);
      else if (have.data !== want.data) have.data = want.data;
    } else {
      from.insertBefore(want, cur);
    }
  }
  while (cur) { const next = cur.nextSibling; cur.remove(); cur = next; }
}
function morph(have, want) {
  for (const { name, value } of want.attributes) if (have.getAttribute(name) !== value) have.setAttribute(name, value);
  for (const { name } of [...have.attributes]) if (!want.hasAttribute(name) && name !== "data-failed") have.removeAttribute(name);
  if (have.nodeName === "INPUT") {
    if (have.type === "checkbox") have.checked = want.checked;
    else if (have !== document.activeElement && !("keep" in have.dataset)) have.value = want.getAttribute("value") || "";
    return;
  }
  morphChildren(have, want);
}

// ---------------------------------------------------------------- engine bridge

const engine = (() => {
  const pending = new Map();
  let next = 1;
  let onPush = () => {};
  // Called by the Android side (MainActivity.kt)
  window.App = {
    reply(id, answer) { const p = pending.get(id); pending.delete(id); if (p) answer.error ? p[1](new Error(answer.error)) : p[0](answer.ok); },
    push(topic, data) { onPush(topic, data); },
    open(page) { if (window.openPage) window.openPage(page); },
    back() { return window.goBack ? window.goBack() : false; },
  };
  const native = window.Native;
  return {
    native,
    listen(callback) {
      onPush = callback;
      if (native) return native.ready();
      const events = new EventSource("/events");
      events.onmessage = e => { const m = JSON.parse(e.data); callback(m.topic, m.data); };
    },
    async call(method, args = {}) {
      if (native) return new Promise((ok, fail) => { pending.set(next, [ok, fail]); native.call(next++, method, JSON.stringify(args)); });
      const answer = await (await fetch("/api/" + method, { method: "POST", body: JSON.stringify(args) })).json();
      if (answer.error) throw new Error(answer.error);
      return answer.ok;
    },
  };
})();

// ---------------------------------------------------------------- formatting

const fmt = {
  minutes(m) { m = Math.max(0, Math.round(m)); return m >= 60 ? `${Math.floor(m / 60)}h ${String(m % 60).padStart(2, "0")}m` : `${m} min`; },
  clock(ms) {
    let s = Math.max(0, Math.floor(ms / 1000));
    const d = Math.floor(s / 86400), h = Math.floor(s / 3600) % 24, m = Math.floor(s / 60) % 60;
    s %= 60;
    const two = n => String(n).padStart(2, "0");
    return d ? `${d}d ${h}h` : h ? `${h}:${two(m)}:${two(s)}` : `${m}:${two(s)}`;
  },
  number(n) { return Number(n || 0).toLocaleString(lang()); },
  hours(h) { return h >= 100 ? fmt.number(Math.round(h)) : (Math.round(h * 10) / 10).toLocaleString(lang()); },
  date(ms) { return new Date(ms).toLocaleString(lang(), { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" }); },
  ago(ms) {
    const m = Math.floor((Date.now() - ms) / 60000);
    return m < 1 ? t("now") : m < 60 ? t("ago", m + " min") : m < 1440 ? t("ago", Math.floor(m / 60) + " h") : fmt.date(ms);
  },
};
/** Live countdown / stopwatch, updated every second without re-rendering. */
const until = ms => html`<span data-until="${ms}">${fmt.clock(ms - Date.now())}</span>`;
const since = ms => html`<span data-since="${ms}">${fmt.clock(Date.now() - ms)}</span>`;
setInterval(() => {
  if (document.hidden) return;
  for (const e of document.querySelectorAll("[data-until]")) e.textContent = fmt.clock(e.dataset.until - Date.now());
  for (const e of document.querySelectorAll("[data-since]")) e.textContent = fmt.clock(Date.now() - e.dataset.since);
  for (const e of document.querySelectorAll("[data-since]")) e.textContent = fmt.clock(Date.now() - e.dataset.since);
}, 1000);

// ---------------------------------------------------------------- icons (24px, stroke)

const ICONS = {
  userplus: "M9 11.500a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM2.500 20c.400-4 3-6 6.500-6s6.100 2 6.500 6M19 8v6M16 11h6",
  home: "M4 11l8-7 8 7v8a1 1 0 0 1-1 1h-4v-6H9v6H5a1 1 0 0 1-1-1z",
  twitch: "M4 5h16v11H4zM8 20h8M10.5 8.2v4.6l4-2.3z",
  steam: "M7 8h10a4 4 0 0 1 4 4l-.6 4a2.3 2.3 0 0 1-4 1.2L15 15.5H9l-1.4 1.700a2.3 2.3 0 0 1-4-1.200L3 12a4 4 0 0 1 4-4zM8 10.500v3M6.5 12h3M15.5 11h.01M17.5 13h.01",
  dst: "M4 10h16v10H4zM3 7h18v3H3zM12 7v13M12 7c-2-4-6-4-6-1.500C6 7 9 7 12 7zM12 7c2-4 6-4 6-1.500C18 7 15 7 12 7z",
  stores: "M5 8.500h14l1 11.500H4zM8.5 8.500V7a3.5 3.5 0 0 1 7 0v1.500", games: "M12 3.500a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM12 9.500v6M5 15.500h14v4.500H5z",
  gear: "M10.3 5.7L10.5 2.9L13.5 2.9L13.7 5.7L15.2 6.4L17.3 4.5L19.5 6.7L17.6 8.8L18.3 10.3L21.1 10.5L21.1 13.5L18.3 13.7L17.6 15.2L19.5 17.3L17.3 19.5L15.2 17.6L13.7 18.3L13.5 21.1L10.5 21.1L10.3 18.3L8.8 17.6L6.7 19.5L4.5 17.3L6.4 15.2L5.7 13.7L2.9 13.5L2.9 10.5L5.7 10.3L6.4 8.8L4.5 6.7L6.7 4.5L8.7 6.4zM12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6z",
  play: "M8 5.500v13l10.5-6.500z", pause: "M8 5v14M16 5v14", check: "M5 12.500l4.5 4.500L19 7.5", close: "M6 6l12 12M18 6L6 18", plus: "M12 5v14M5 12h14",
  search: "M11 5a6 6 0 1 0 0 12 6 6 0 0 0 0-12zM15.5 15.5L20 20", link: "M14 5h5v5M19 5l-8 8M10 6H6a1 1 0 0 0-1 1v11a1 1 0 0 0 1 1h11a1 1 0 0 0 1-1v-4",
  star: "M12 4l2.4 5.1 5.6.700-4.1 3.9 1.1 5.500L12 16.500l-5 2.7 1.1-5.500L4 9.800l5.6-.700z", cards: "M8 6h10v14H8zM5 17V4h9M11 13l2-2.5 2 2.5-2 2.500z",
  clock: "M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 8v4.500l3 1.8", trophy: "M8 4h8v6a4 4 0 0 1-8 0zM8 6H5c0 3 1 4.5 3 4.500M16 6h3c0 3-1 4.5-3 4.500M12 14v3M9 20h6M10 17h4",
  bell: "M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15zM10 21h4", users: "M9 11a3.500 3.500 0 1 0 0-7 3.500 3.500 0 0 0 0 7zM2.500 20c0-3.500 3-5.500 6.500-5.500s6.500 2 6.500 5.500M16 4.500a3.500 3.500 0 0 1 0 6.300M18 14.800c2.200.700 3.500 2.500 3.500 5.200", mail: "M4 6h16v12H4zM4 7l8 6 8-6", share: "M12 15V4M8 8l4-4 4 4M5 13v6h14v-6", refresh: "M19 8a8 8 0 1 0 1 5M19 4v4h-4", lock: "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3", chevron: "M9 6l6 6-6 6", heart: "M12 20s-7.5-4.600-7.500-10A4.200 4.200 0 0 1 12 7.300 4.200 4.200 0 0 1 19.500 10c0 5.400-7.500 10-7.500 10z", bag: "M5 8.500h14l1 11.500H4zM8.5 8.500V7a3.5 3.5 0 0 1 7 0v1.500", bell: "M6 16v-5a6 6 0 0 1 12 0v5l1.500 2h-15zM10 20.500h4", back: "M15 6l-6 6 6 6", up: "M6 15l6-6 6 6", down: "M6 9l6 6 6-6",
  eye: "M3 12c3-5 6-6 9-6s6 1 9 6c-3 5-6 6-9 6s-6-1-9-6zM12 9.500a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z", moon: "M19 14.500A8 8 0 0 1 9.5 5a7.5 7.5 0 1 0 9.5 9.500z", alert: "M12 4l9 16H3zM12 10v4.500M12 17.200v.1", list: "M5 7h14M5 12h14M5 17h9",
};
// Store logos, filled (Simple Icons, CC0; the brands belong to their owners)
const LOGOS = {
  valorant: "M23.792 2.152a.252.252 0 0 0-.098.083c-3.384 4.23-6.769 8.46-10.15 12.69-.107.093-.025.288.119.265 2.439.003 4.877 0 7.316.001a.66.66 0 0 0 .552-.25c.774-.967 1.55-1.934 2.324-2.903a.72.72 0 0 0 .144-.49c-.002-3.077 0-6.153-.003-9.23.016-.11-.1-.206-.204-.167zM.077 2.166c-.077.038-.074.132-.076.205.002 3.074.001 6.15.001 9.225a.679.679 0 0 0 .158.463l7.64 9.55c.12.152.308.25.505.247 2.455 0 4.91.003 7.365 0 .142.02.222-.174.116-.265C10.661 15.176 5.526 8.766.4 2.35c-.08-.094-.174-.272-.322-.184z",
  steam: "M11.979 0C5.678 0 .511 4.86.022 11.037l6.432 2.658c.545-.371 1.203-.59 1.912-.59.063 0 .125.004.188.006l2.861-4.142V8.91c0-2.495 2.028-4.524 4.524-4.524 2.494 0 4.524 2.031 4.524 4.527s-2.03 4.525-4.524 4.525h-.105l-4.076 2.911c0 .052.004.105.004.159 0 1.875-1.515 3.396-3.39 3.396-1.635 0-3.016-1.173-3.331-2.727L.436 15.27C1.862 20.307 6.486 24 11.979 24c6.627 0 11.999-5.373 11.999-12S18.605 0 11.979 0zM7.54 18.21l-1.473-.61c.262.543.714.999 1.314 1.25 1.297.539 2.793-.076 3.332-1.375.263-.63.264-1.319.005-1.949s-.75-1.121-1.377-1.383c-.624-.26-1.29-.249-1.878-.03l1.523.63c.956.4 1.409 1.5 1.009 2.455-.397.957-1.497 1.41-2.454 1.012H7.54zm11.415-9.303c0-1.662-1.353-3.015-3.015-3.015-1.665 0-3.015 1.353-3.015 3.015 0 1.665 1.35 3.015 3.015 3.015 1.663 0 3.015-1.35 3.015-3.015zm-5.273-.005c0-1.252 1.013-2.266 2.265-2.266 1.249 0 2.266 1.014 2.266 2.266 0 1.251-1.017 2.265-2.266 2.265-1.253 0-2.265-1.014-2.265-2.265z",
  epic: "M3.537 0C2.165 0 1.66.506 1.66 1.879V18.44a4.262 4.262 0 00.02.433c.031.3.037.59.316.92.027.033.311.245.311.245.153.075.258.13.43.2l8.335 3.491c.433.199.614.276.928.27h.002c.314.006.495-.071.928-.27l8.335-3.492c.172-.07.277-.124.43-.2 0 0 .284-.211.311-.243.28-.33.285-.621.316-.92a4.261 4.261 0 00.02-.434V1.879c0-1.373-.506-1.88-1.878-1.88zm13.366 3.11h.68c1.138 0 1.688.553 1.688 1.696v1.88h-1.374v-1.8c0-.369-.17-.54-.523-.54h-.235c-.367 0-.537.17-.537.539v5.81c0 .369.17.54.537.54h.262c.353 0 .523-.171.523-.54V8.619h1.373v2.143c0 1.144-.562 1.71-1.7 1.71h-.694c-1.138 0-1.7-.566-1.7-1.71V4.82c0-1.144.562-1.709 1.7-1.709zm-12.186.08h3.114v1.274H6.117v2.603h1.648v1.275H6.117v2.774h1.74v1.275h-3.14zm3.816 0h2.198c1.138 0 1.7.564 1.7 1.708v2.445c0 1.144-.562 1.71-1.7 1.71h-.799v3.338h-1.4zm4.53 0h1.4v9.201h-1.4zm-3.13 1.235v3.392h.575c.354 0 .523-.171.523-.54V4.965c0-.368-.17-.54-.523-.54zm-3.74 10.147a1.708 1.708 0 01.591.108 1.745 1.745 0 01.49.299l-.452.546a1.247 1.247 0 00-.308-.195.91.91 0 00-.363-.068.658.658 0 00-.28.06.703.703 0 00-.224.163.783.783 0 00-.151.243.799.799 0 00-.056.299v.008a.852.852 0 00.056.31.7.7 0 00.157.245.736.736 0 00.238.16.774.774 0 00.303.058.79.79 0 00.445-.116v-.339h-.548v-.565H7.37v1.255a2.019 2.019 0 01-.524.307 1.789 1.789 0 01-.683.123 1.642 1.642 0 01-.602-.107 1.46 1.46 0 01-.478-.3 1.371 1.371 0 01-.318-.455 1.438 1.438 0 01-.115-.58v-.008a1.426 1.426 0 01.113-.57 1.449 1.449 0 01.312-.46 1.418 1.418 0 01.474-.309 1.58 1.58 0 01.598-.111 1.708 1.708 0 01.045 0zm11.963.008a2.006 2.006 0 01.612.094 1.61 1.61 0 01.507.277l-.386.546a1.562 1.562 0 00-.39-.205 1.178 1.178 0 00-.388-.07.347.347 0 00-.208.052.154.154 0 00-.07.127v.008a.158.158 0 00.022.084.198.198 0 00.076.066.831.831 0 00.147.06c.062.02.14.04.236.061a3.389 3.389 0 01.43.122 1.292 1.292 0 01.328.17.678.678 0 01.207.24.739.739 0 01.071.337v.008a.865.865 0 01-.081.382.82.82 0 01-.229.285 1.032 1.032 0 01-.353.18 1.606 1.606 0 01-.46.061 2.16 2.16 0 01-.71-.116 1.718 1.718 0 01-.593-.346l.43-.514c.277.223.578.335.9.335a.457.457 0 00.236-.05.157.157 0 00.082-.142v-.008a.15.15 0 00-.02-.077.204.204 0 00-.073-.066.753.753 0 00-.143-.062 2.45 2.45 0 00-.233-.062 5.036 5.036 0 01-.413-.113 1.26 1.26 0 01-.331-.16.72.72 0 01-.222-.243.73.73 0 01-.082-.36v-.008a.863.863 0 01.074-.359.794.794 0 01.214-.283 1.007 1.007 0 01.34-.185 1.423 1.423 0 01.448-.066 2.006 2.006 0 01.025 0zm-9.358.025h.742l1.183 2.81h-.825l-.203-.499H8.623l-.198.498h-.81zm2.197.02h.814l.663 1.08.663-1.08h.814v2.79h-.766v-1.602l-.711 1.091h-.016l-.707-1.083v1.593h-.754zm3.469 0h2.235v.658h-1.473v.422h1.334v.61h-1.334v.442h1.493v.658h-2.255zm-5.3.897l-.315.793h.624zm-1.145 5.19h8.014l-4.09 1.348z",
  gog: "M7.15 15.24H4.36a.4.4 0 0 0-.4.4v2c0 .21.18.4.4.4h2.8v1.32h-3.5c-.56 0-1.02-.46-1.02-1.03v-3.39c0-.56.46-1.02 1.03-1.02h3.48v1.32zM8.16 11.54c0 .58-.47 1.05-1.05 1.05H2.63v-1.35h3.78a.4.4 0 0 0 .4-.4V6.39a.4.4 0 0 0-.4-.4H4.39a.4.4 0 0 0-.41.4v2.02c0 .23.18.4.4.4H6v1.35H3.68c-.58 0-1.05-.46-1.05-1.04V5.68c0-.57.47-1.04 1.05-1.04H7.1c.58 0 1.05.47 1.05 1.04v5.86zM21.36 19.36h-1.32v-4.12h-.93a.4.4 0 0 0-.4.4v3.72h-1.33v-4.12h-.93a.4.4 0 0 0-.4.4v3.72h-1.33v-4.42c0-.56.46-1.02 1.03-1.02h5.61v5.44zM21.37 11.54c0 .58-.47 1.05-1.05 1.05h-4.48v-1.35h3.78a.4.4 0 0 0 .4-.4V6.39a.4.4 0 0 0-.4-.4h-2.03a.4.4 0 0 0-.4.4v2.02c0 .23.18.4.4.4h1.62v1.35H16.9c-.58 0-1.05-.46-1.05-1.04V5.68c0-.57.47-1.04 1.05-1.04h3.43c.58 0 1.05.47 1.05 1.04v5.86zM13.72 4.64h-3.44c-.58 0-1.04.47-1.04 1.04v3.44c0 .58.46 1.04 1.04 1.04h3.44c.57 0 1.04-.46 1.04-1.04V5.68c0-.57-.47-1.04-1.04-1.04m-.3 1.75v2.02a.4.4 0 0 1-.4.4h-2.03a.4.4 0 0 1-.4-.4V6.4c0-.22.17-.4.4-.4H13c.23 0 .4.18.4.4zM12.63 13.92H9.24c-.57 0-1.03.46-1.03 1.02v3.39c0 .57.46 1.03 1.03 1.03h3.39c.57 0 1.03-.46 1.03-1.03v-3.39c0-.56-.46-1.02-1.03-1.02m-.3 1.72v2a.4.4 0 0 1-.4.4v-.01H9.94a.4.4 0 0 1-.4-.4v-1.99c0-.22.18-.4.4-.4h2c.22 0 .4.18.4.4zM23.49 1.1a1.74 1.74 0 0 0-1.24-.52H1.75A1.74 1.74 0 0 0 0 2.33v19.34a1.74 1.74 0 0 0 1.75 1.75h20.5A1.74 1.74 0 0 0 24 21.67V2.33c0-.48-.2-.92-.51-1.24m0 20.58a1.23 1.23 0 0 1-1.24 1.24H1.75A1.23 1.23 0 0 1 .5 21.67V2.33a1.23 1.23 0 0 1 1.24-1.24h20.5a1.24 1.24 0 0 1 1.24 1.24v19.34z",
};
const logo = id => raw(`<svg class="i logo" viewBox="0 0 24 24" aria-hidden="true"><path d="${LOGOS[id]}"/></svg>`);
const icon = (name, cls = "") => raw(`<svg class="i ${cls}" viewBox="0 0 24 24" aria-hidden="true"><path d="${ICONS[name]}"/></svg>`);
