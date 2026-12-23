// Draws the app icon and writes every size into app/src/main/res and docs/.   node tools/make_icon.mjs
// An all-white controller, tilted and larger than the frame, falling asleep under three growing Zs.
import { mkdir, writeFile } from "node:fs/promises";
import { createRequire } from "node:module";

const RES = new URL("../app/src/main/res/", import.meta.url).pathname, DOCS = new URL("../docs/", import.meta.url).pathname;

// Controller space: about 220 wide, centred, y down. Only the right half is given, the left mirrors it.
const HALF = [["L", 44, -52], ["C", 66, -52, 81, -47, 89, -27], ["C", 98, -4, 110, 32, 111, 60], ["C", 112, 84, 102, 95, 89, 95], ["C", 74, 95, 67, 79, 60, 62], ["C", 54, 47, 46, 41, 33, 41], ["L", 0, 41]];
function outline() {
  let d = "M0,-52", at = [0, -52]; const back = [];
  for (const [op, ...p] of HALF) { d += op + p.join(","); back.unshift([op, at, p]); at = p.slice(-2); }
  for (const [op, [x, y], p] of back) d += op === "L" ? `L${-x},${y}` : `C${-p[2]},${p[3]},${-p[0]},${p[1]},${-x},${y}`;
  return d + "Z";
}
const SHELL = outline();
const circle = (x, y, r) => `M${x - r},${y}A${r},${r},0,1,0,${x + r},${y}A${r},${r},0,1,0,${x - r},${y}Z`;
const plus = (x, y, r, w, c) => { // a rounded plus: the d-pad
  const o = r - w, q = (dx, dy) => `q${dx},${dy}`;
  return `M${x - w + c},${y - r}h${2 * (w - c)}${q(c, 0)} ${c},${c}v${o - c}h${o - c}${q(c, 0)} ${c},${c}v${2 * (w - c)}${q(0, c)} ${-c},${c}h${c - o}v${o - c}${q(0, c)} ${-c},${c}h${-2 * (w - c)}${q(-c, 0)} ${-c},${-c}v${c - o}h${c - o}${q(-c, 0)} ${-c},${-c}v${-2 * (w - c)}${q(0, -c)} ${c},${-c}h${o - c}v${c - o}${q(0, -c)} ${c},${-c}Z`;
};
const DPAD = plus(-62, -14, 17, 6, 3), DPAD_CAP = plus(-62, -14.6, 14.2, 3.4, 1.8);
const SPOTS = [[0, -1], [1, 0], [0, 1], [-1, 0]].map(([x, y]) => [62 + x * 12.5, -14 + y * 12.5]);
const BUTTONS = SPOTS.map(([x, y]) => circle(x, y, 5.8)).join(""), CAPS = SPOTS.map(([x, y]) => circle(x, y - .5, 4)).join("");
const STICKS = [-30, 30], WELLS = STICKS.map(x => circle(x, 19, 19)).join("");
// flat version for the one-colour icons: details cut out of one white shape
const LOGO = SHELL + DPAD + BUTTONS + WELLS + STICKS.map(x => circle(x, 19, 12.4)).join("");
const GRIP = "M88,-70C92,-20,86,30,96,120L160,120L160,-70Z"; // where the right-hand grip turns away from the light

const POSE = { x: 45.5, y: 70, angle: -20, scale: .405 }; // on the 108x108 icon canvas; launchers show about the central 72
const ZS = [[42, 44.6, 5.8], [49.4, 36.4, 8], [59.2, 26.4, 10.8]], TILT = -9 * Math.PI / 180;
const zed = ([cx, cy, s]) => "M" + [[-.5, -.5], [.5, -.5], [.5, -.265], [-.13, .265], [.5, .265], [.5, .5], [-.5, .5], [-.5, .265], [.13, -.265], [-.5, -.265]]
  .map(([x, y]) => `${(cx + (x * Math.cos(TILT) - y * Math.sin(TILT)) * s).toFixed(2)},${(cy + (x * Math.sin(TILT) + y * Math.cos(TILT)) * s).toFixed(2)}`).join("L") + "Z";

const stops = list => list.map(([o, c]) => `<stop offset="${o}" stop-color="${c}"/>`).join("");
const DEFS = `<defs><linearGradient id="bg" x1=".3" y1="1" x2=".6" y2="0">${stops([[.08, "#74747f"], [.42, "#2c2c33"], [.8, "#08080a"], [1, "#000"]])}</linearGradient>
  <linearGradient id="shell" gradientUnits="userSpaceOnUse" x1="-70" y1="-60" x2="60" y2="110">${stops([[0, "#ffffff"], [.5, "#f3f4f7"], [1, "#a7aab8"]])}</linearGradient>
  <linearGradient id="cut" gradientUnits="userSpaceOnUse" x1="-90" y1="-40" x2="80" y2="50">${stops([[0, "#8a8d9b"], [.5, "#5b5d69"], [1, "#25262c"]])}</linearGradient>
  <linearGradient id="key" gradientUnits="userSpaceOnUse" x1="-90" y1="-40" x2="80" y2="50">${stops([[0, "#b9bcc8"], [.5, "#8c8f9c"], [1, "#4c4e59"]])}</linearGradient>
  <linearGradient id="cap" x1=".2" y1="0" x2=".7" y2="1">${stops([[0, "#ffffff"], [1, "#b3b6c3"]])}</linearGradient><linearGradient id="dish" x1=".3" y1="0" x2=".7" y2="1">${stops([[0, "#b6b9c6"], [1, "#fbfbfd"]])}</linearGradient>
  <linearGradient id="rim" x1="0" y1="0" x2="0" y2="1">${stops([[0, "#ffffff"], [.55, "#ffffff00"]])}</linearGradient>
  <filter id="soft" x="-60%" y="-30%" width="220%" height="160%"><feGaussianBlur stdDeviation="11"/></filter>
  <filter id="shadow" x="-30%" y="-30%" width="160%" height="160%"><feDropShadow dx="0" dy="6" stdDeviation="7" flood-color="#000" flood-opacity=".55"/></filter>
  <clipPath id="body"><path d="${SHELL}"/></clipPath></defs>`;
const ART = `<g filter="url(#shadow)"><g transform="translate(${POSE.x} ${POSE.y}) rotate(${POSE.angle}) scale(${POSE.scale})">
  <path d="${SHELL}" fill="url(#shell)"/><g clip-path="url(#body)"><path d="${GRIP}" fill="#5d6072" fill-opacity=".5" filter="url(#soft)"/><path d="${SHELL}" fill="none" stroke="url(#rim)" stroke-width="5"/></g>
  <rect x="-13" y="-30" width="26" height="5" rx="2.5" fill="url(#cut)"/>
  <path d="${DPAD}${BUTTONS}${WELLS}" fill="url(#cut)"/><path d="${DPAD_CAP}${CAPS}" fill="url(#key)"/>
  ${STICKS.map(x => `<circle cx="${x}" cy="18.4" r="13.4" fill="url(#cap)"/><circle cx="${x}" cy="18.4" r="8.6" fill="url(#dish)"/>`).join("")}</g></g>
  <path d="${ZS.map(zed).join("")}" fill="#fff" stroke="#fff" stroke-width=".6" stroke-linejoin="round"/>`;
const svg = (box, inner, clip = "") => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${box}">${DEFS}${clip}${inner}</svg>`;
const BACK = `<rect width="108" height="108" fill="url(#bg)"/>`;
const foreground = svg("0 0 108 108", ART);
const tile = svg("18 18 72 72", `<g clip-path="url(#tile)">${BACK}${ART}</g>`, `<clipPath id="tile"><rect x="18" y="18" width="72" height="72" rx="17"/></clipPath>`);

// Android 13 themed icons and the status bar use a one-colour shape
const group = (body, p) => `    <group android:translateX="${p.x}" android:translateY="${p.y}" android:rotation="${p.angle}" android:scaleX="${p.scale}" android:scaleY="${p.scale}">\n${body}    </group>\n`;
const mono = `        <path android:fillColor="#FFFFFF" android:fillType="evenOdd" android:pathData="${LOGO}" />\n`;
const vector = (dp, size, body) => `<!-- Generated by tools/make_icon.mjs -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="${dp}dp" android:height="${dp}dp" android:viewportWidth="${size}" android:viewportHeight="${size}">\n${body}</vector>\n`;
const letters = list => `    <path android:fillColor="#FFFFFF" android:pathData="${list.map(zed).join("")}" />\n`;
const statusBody = `        <path android:fillColor="#FFFFFF" android:fillType="evenOdd" android:pathData="${SHELL}${circle(-34, 0, 13)}${circle(34, 0, 13)}" />\n`;
const background = `<!-- Generated by tools/make_icon.mjs -->
<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="linear" android:startX="32" android:startY="108" android:endX="65" android:endY="0">
                <item android:offset="0.08" android:color="#74747F" />
                <item android:offset="0.42" android:color="#2C2C33" />
                <item android:offset="0.8" android:color="#08080A" />
                <item android:offset="1" android:color="#000000" />
            </gradient>
        </aapt:attr>
    </path>
</vector>
`;

const { chromium } = createRequire(import.meta.url)("playwright");
const browser = await chromium.launch();
async function png(markup, size, path) {
  const page = await browser.newPage({ viewport: { width: size, height: size } });
  await page.setContent(`<style>body{margin:0}svg{display:block;width:${size}px;height:${size}px}</style>${markup}`);
  await mkdir(path.replace(/[^/]+$/, ""), { recursive: true });
  await page.screenshot({ path, omitBackground: true });
  await page.close();
}
const DENSITY = { mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4 };
await Promise.all([
  ...Object.entries(DENSITY).flatMap(([name, k]) => [png(foreground, 108 * k, `${RES}drawable-${name}/ic_foreground.png`), png(tile, 48 * k, `${RES}mipmap-${name}/ic_launcher.png`)]),
  png(tile, 480, `${RES}drawable-xxhdpi/splash.png`), png(tile, 512, `${DOCS}icon.png`),
  writeFile(`${RES}drawable/ic_background.xml`, background),
  writeFile(`${RES}drawable/ic_monochrome.xml`, vector(108, 108, group(mono, POSE) + letters(ZS))),
  writeFile(`${RES}drawable/ic_stat.xml`, vector(24, 24, group(statusBody, { x: 11, y: 14.4, angle: -12, scale: .09 }) + letters([[12.6, 6.4, 3.2], [17.8, 3.8, 5]]))),
]);
await browser.close();
