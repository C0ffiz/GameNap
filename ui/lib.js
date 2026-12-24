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
}, 1000);

// ---------------------------------------------------------------- icons (24px, stroke)

const ICONS = {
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
  refresh: "M19 8a8 8 0 1 0 1 5M19 4v4h-4", lock: "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3", chevron: "M9 6l6 6-6 6", back: "M15 6l-6 6 6 6", up: "M6 15l6-6 6 6", down: "M6 9l6 6 6-6",
  eye: "M3 12c3-5 6-6 9-6s6 1 9 6c-3 5-6 6-9 6s-6-1-9-6zM12 9.500a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z", moon: "M19 14.500A8 8 0 0 1 9.5 5a7.5 7.5 0 1 0 9.5 9.500z", alert: "M12 4l9 16H3zM12 10v4.500M12 17.200v.1", list: "M5 7h14M5 12h14M5 17h9",
};
const icon = (name, cls = "") => raw(`<svg class="i ${cls}" viewBox="0 0 24 24" aria-hidden="true"><path d="${ICONS[name]}"/></svg>`);
