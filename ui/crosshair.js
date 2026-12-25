"use strict";
// VALORANT's crosshair codes (`0;P;c;5;h;0;0l;4`): what the game's own "import profile code" takes. A code names only what
// differs from the default crosshair. Keys and defaults were learned from windowsedd/ValoUtils (MIT, © 2026 windowsed).

const Aim = (() => {
  /** Section "" is the profile; P the crosshair, A aiming down sights, S the sniper's dot. */
  const LINE = (n, t, l, o, a, m) => ({ [n + "b"]: 1, [n + "t"]: t, [n + "l"]: l, [n + "v"]: l, [n + "g"]: 0, [n + "o"]: o, [n + "a"]: a, [n + "m"]: m, [n + "s"]: 1, [n + "f"]: 1, [n + "e"]: 1 });
  const MAIN = { c: 0, u: "FFFFFFFF", h: 1, t: 1, o: 0.5, d: 0, z: 2, a: 1, f: 1, m: 0, ...LINE(0, 2, 6, 3, 0.8, 0), ...LINE(1, 2, 2, 10, 0.35, 1) };
  const DEFAULTS = { "": { s: 0, p: 1 }, P: MAIN, A: MAIN, S: { d: 1, c: 7, t: "FF0000FF", s: 1, o: 0.8 } };
  const COLORS = ["FFFFFF", "00FF00", "7FFF00", "DFFF00", "FFFF00", "00FFFF", "FF00FF", "FF0000"];
  const TEXT_KEYS = { P: "u", A: "u", S: "t" };

  /** Null if it isn't one. Keys we don't know stay, and go back into the code. */
  function parse(code) {
    const parts = String(code).trim().split(";");
    if (parts[0] !== "0" || parts.length > 200) return null;
    const aim = { "": {}, P: {}, A: {}, S: {} };
    let section = "";
    for (let i = 1; i < parts.length; ) {
      if (/^[PAS]$/.test(parts[i])) { section = parts[i++]; continue; }
      const key = parts[i], value = parts[i + 1];
      if (!/^[01]?[a-z]$/.test(key) || value === undefined) return null;
      if (key === TEXT_KEYS[section] ? !/^[0-9a-f]{6}([0-9a-f]{2})?$/i.test(value) : !/^-?\d*\.?\d+$/.test(value)) return null;
      aim[section][key] = key === TEXT_KEYS[section] ? value.toUpperCase().padEnd(8, "F") : +value;
      i += 2;
    }
    return aim;
  }
  const get = (aim, section, key) => key in aim[section] ? aim[section][key] : DEFAULTS[section][key];
  function code(aim) {
    const out = ["0"];
    for (const section of ["", "P", "A", "S"]) {
      if (section === "A" && (!get(aim, "", "s") || get(aim, "", "p")) || section === "S" && !get(aim, "", "s")) continue;
      const known = Object.keys(DEFAULTS[section]), keys = [...known, ...Object.keys(aim[section]).filter(k => !known.includes(k))].filter(k => k in aim[section] && aim[section][k] !== DEFAULTS[section][k]);
      const custom = TEXT_KEYS[section], shown = keys.filter(k => k !== custom || get(aim, section, "c") === 8);
      if (!shown.length) continue;
      if (section) out.push(section);
      for (const k of shown) out.push(k, typeof aim[section][k] === "number" ? String(Math.round(aim[section][k] * 1000) / 1000) : aim[section][k]);
    }
    return out.join(";");
  }
  /** `#RRGGBB` of a section. */
  const color = (aim, section) => { const c = get(aim, section, "c"); return "#" + (c === 8 ? get(aim, section, TEXT_KEYS[section]).slice(0, 6) : COLORS[c] || COLORS[0]); };

  /** The crosshair standing still, in the middle of a 100 × 100 picture; [zoom]: pixels of the game per unit. */
  function shapes(aim, section, zoom = 1) {
    const v = key => +get(aim, section, key), fill = color(aim, section), out = [];
    const box = (x, y, w, h, opacity, line) => {
      if (line > 0) out.push({ x: x - line, y: y - line, w: w + 2 * line, h: h + 2 * line, fill: "#000", opacity: v("o"), hole: { x, y, w, h } });
      out.push({ x, y, w, h, fill, opacity });
    };
    if (section === "S") { if (v("d")) { const r = v("s") * 1.5; out.push({ dot: true, r, fill, opacity: v("o") }); } }
    else {
      const line = v("h") ? v("t") : 0;
      if (v("d")) box(-v("z") / 2, -v("z") / 2, v("z"), v("z"), v("a"), line);
      for (const n of [0, 1]) if (v(n + "b") && v(n + "t") > 0) {
        const thick = v(n + "t"), wide = v(n + "l"), tall = v(n + "g") ? v(n + "v") : wide, gap = v(n + "o") + (v(n + "f") && !v("m") ? 4 : 0);
        if (wide > 0) for (const x of [-gap - wide, gap]) box(x, -thick / 2, wide, thick, v(n + "a"), line);
        if (tall > 0) for (const y of [-gap - tall, gap]) box(-thick / 2, y, thick, tall, v(n + "a"), line);
      }
    }
    return out.map(s => s.dot ? html`<circle cx="50" cy="50" r="${s.r * zoom}" fill="${s.fill}" opacity="${s.opacity}"/>`
      : s.hole ? html`<path fill-rule="evenodd" fill="#000" opacity="${s.opacity}" d="${rect(s, zoom)}${rect(s.hole, zoom)}"/>`
      : html`<path fill="${s.fill}" opacity="${s.opacity}" d="${rect(s, zoom)}"/>`);
  }
  const rect = (s, z) => `M${50 + s.x * z} ${50 + s.y * z}h${s.w * z}v${s.h * z}h${-s.w * z}z`;
  const picture = (aim, section = "P", zoom = 1.6) => html`<svg viewBox="0 0 100 100" shape-rendering="crispEdges" aria-hidden="true">${shapes(aim, section, zoom)}</svg>`;

  return { parse, code, get, color, picture, COLORS, DEFAULTS, TEXT_KEYS };
})();
