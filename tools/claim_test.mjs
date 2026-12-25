// Runs the claim script (core/src/main/resources/epic-claim.js) in Chromium against stand-ins of Epic's
// product page and checkout: free, paid, captcha, terms, region… No store is contacted.   node tools/claim_test.mjs
import { readFile } from "node:fs/promises";
import { createRequire } from "node:module";
const { chromium } = createRequire(import.meta.url)("playwright");
const script = await readFile(new URL("../core/src/main/resources/epic-claim.js", import.meta.url), "utf8");

/** Product page: `button` = its buy button; pressing it opens `quick` (a dialog) or the checkout frame. */
const product = ({ button = "Get", signedIn = "true", body = "", quick = "", title = "Game" }) => `<link rel="icon" href="data:,"><title>${title}</title><egs-navigation isloggedin="${signedIn}"></egs-navigation><h1>Game</h1>${body}
  <button>Get</button><button data-testid="purchase-cta-button" id="cta">${button}</button>
  <script>window.presses = []; cta.onclick = () => { presses.push("cta"); ${quick ? `document.body.insertAdjacentHTML("beforeend", ${JSON.stringify(quick)});` : `const f = document.createElement("iframe"); f.src = "/purchase?offers=1"; f.width = 380; f.height = 500; document.body.append(f);`} };
  addEventListener("message", e => { presses.push(e.data); if (e.data === "owned") cta.textContent = "In Library"; });</script>`;
const order = ({ label = "Add to library", total = "$0.00", after = `document.body.textContent = "Thanks for your order!"`, extra = "" }) => `<div>Price <span>$59.99</span></div><div>Discount <span>-$59.99</span></div><div><span>Total</span><span>${total}</span></div>${extra}
  <button id="b">${label}</button><script>b.onclick = () => { parent.postMessage("order", "*"); ${after} };</script>`;
const captcha = `<iframe id="talon_frame_checkout_free_prod" src="https://talon.example/x" style="display:block;width:320px;height:400px"></iframe>`;

const cases = {
  "free game": { page: {}, checkout: {}, ends: "done", presses: "cta,order" },
  "free game, page in Portuguese": { page: { button: "Obter" }, checkout: { label: "Adicionar à biblioteca", after: `document.body.textContent = "Obrigado pelo seu pedido!"` }, ends: "done", presses: "cta,order" },
  "EU consent after the order": { page: {}, checkout: { after: `document.body.insertAdjacentHTML("beforeend", "<button id=c>I accept</button>"); c.onclick = () => { parent.postMessage("consent", "*"); parent.postMessage("owned", "*"); };` }, ends: "done", presses: "cta,order,consent,owned" },
  "quick dialog without a checkout": { page: { quick: `<div role="dialog"><button onclick="presses.push('order');cta.textContent='In Library'">Add to library</button></div>` }, ends: "done", presses: "cta,order" },
  "checkout wants money": { page: {}, checkout: { label: "Pay Now", total: "$59.99" }, ends: "hold:pay now", presses: "cta" },
  "free label but a total to pay": { page: {}, checkout: { total: "$5.00" }, ends: "hold:total", presses: "cta" },
  "place order is a paid order": { page: {}, checkout: { label: "Place Order" }, ends: "hold:place order", presses: "cta" },
  "captcha before the order": { page: {}, checkout: { extra: captcha }, ends: "user:captcha", presses: "cta" },
  "preloaded captcha off screen": { page: {}, checkout: { extra: `<div style="position:absolute;top:-10000px">${captcha}</div>` }, ends: "done", presses: "cta,order" },
  "checkout error": { page: {}, checkout: { after: `document.body.textContent = "An error occurred while processing your request"` }, ends: "user:error", presses: "cta,order" },
  "made for another device": { page: { quick: `<div role="dialog">This product is not compatible with your current device<button onclick="this.parentNode.remove();presses.push('go');cta.textContent='In Library'">Continue</button></div>` }, ends: "done", presses: "cta,go" },
  "terms to accept": { page: { quick: `<div role="dialog">End User License Agreement<input type="checkbox" id="agree"><button>Accept</button></div>` }, ends: "user:terms", presses: "cta" },
  "already owned": { page: { button: "In Library" }, ends: "owned", presses: "" },
  "on sale, not free": { page: { button: "Buy Now" }, ends: "hold:buy now", presses: "" },
  "signed out": { page: { signedIn: "false" }, ends: "signed_out", presses: "" },
  "sign-in unknown yet": { page: { signedIn: "" }, ends: "wait", presses: "" },
  "age question": { page: { button: "", body: `<section data-testid="content-gate">This game contains mature content<button>Continue</button></section>` }, ends: "user:age", presses: "" },
  "region": { page: { button: "", body: `<section data-testid="content-gate">This content is currently unavailable in your platform or region.</section>` }, ends: "unavailable", presses: "" },
  "browser check": { page: { title: "Just a moment..." }, ends: "user:security", presses: "" },
  "add-on without its base game": { page: { button: "Requires base game" }, ends: "user:base_game", presses: "" },
};

const browser = await chromium.launch();
const failures = [];
await Promise.all(Object.entries(cases).map(async ([name, c]) => {
  const page = await browser.newPage({ viewport: { width: 411, height: 822 } });
  await page.route(/^https:/, r => {
    const url = new URL(r.request().url());
    r.fulfill({ contentType: "text/html; charset=utf-8", body: url.hostname !== "store.epicgames.com" ? "captcha" : url.pathname === "/purchase" ? order(c.checkout || {}) : product(c.page) });
  });
  await page.goto("https://store.epicgames.com/en-US/p/game");
  const look = await page.evaluate(script.replace("__ACT__", "false"));
  let step = "";
  const steps = [];
  for (let i = 0; i < 14; i++) {
    step = await page.evaluate(script.replace("__ACT__", "true"));
    if (step !== steps.at(-1)) steps.push(step);
    if (/^(done|owned|user:|unavailable|signed_out)/.test(step)) break;
    await page.waitForTimeout(120);
  }
  const presses = String(await page.evaluate(() => presses.join()));
  if (step !== c.ends || presses !== c.presses) failures.push(`${name}: ended ${steps.join(" > ")} with presses [${presses}]; expected ${c.ends} [${c.presses}]`);
  const told = await page.evaluate(script.replace("__ACT__", '"describe"'));
  if (!told.startsWith("store.epicgames.com/en-US/p/game; signed in:") || told.includes("?offers")) failures.push(`${name}: describes itself as ${told}`);
  if (name.startsWith("checkout wants") && !told.includes("frame store.epicgames.com/purchase 384x504: pay now")) failures.push(`${name}: the frame is missing in ${told}`);
  if (look.startsWith("press")) failures.push(`${name}: looking pressed a button`);
  await page.close();
}));

// GOG: two requests from the front page
const gog = await readFile(new URL("../core/src/main/resources/gog-claim.js", import.meta.url), "utf8");
const gogCases = {
  "claims": { status: [200, '{"isClaimed":false}'], claim: [200, "{}"], ends: "done", asked: "status,claim" },
  "claims, answered as created": { status: [200, '{"isClaimed":false}'], claim: [201, "{}"], ends: "done", asked: "status,claim" },
  "has it already": { status: [200, '{"isClaimed":true}'], ends: "owned", asked: "status" },
  "claimed meanwhile": { status: [200, '{"isClaimed":false}'], claim: [409, '{"message":"Already claimed"}'], ends: "owned", asked: "status,claim" },
  "signed out": { status: [401, '{"message":"Unauthorized"}'], ends: "signed_out", asked: "status" },
  "no giveaway": { status: [404, ""], ends: "gone", asked: "status" },
  "giveaway ended": { status: [200, '{"isClaimed":false}'], claim: [400, '{"message":"Giveaway has ended"}'], ends: "gone", asked: "status,claim" },
  "unknown answer": { status: [200, '{"isClaimed":false}'], claim: [200, '{"message":"Something new"}'], ends: "user:error", asked: "status,claim" },
  "comes back from the sign-in": { start: "https://embed.gog.com/on_login_success?origin=client&code=secret", status: [200, '{"isClaimed":true}'], ends: "owned", asked: "status" },
  "sign-in form": { start: "https://login.gog.com/auth", ends: "signed_out", asked: "" },
};
await Promise.all(Object.entries(gogCases).map(async ([name, c]) => {
  const page = await browser.newPage(), asked = [];
  await page.route(/^https:/, r => {
    const what = /giveaway\/(\w+)$/.exec(r.request().url())?.[1];
    if (!what) return r.fulfill({ contentType: "text/html", body: `<link rel="icon" href="data:,"><title>GOG</title>` });
    asked.push(what); r.fulfill({ status: c[what][0], contentType: "application/json", body: c[what][1] });
  });
  await page.goto(c.start || "https://www.gog.com/en/#giveaway");
  const run = mode => page.evaluate(gog.replace("__ACT__", mode)).catch(() => "wait"); // the page may be moving on
  let look = "wait", step = "wait";
  for (let i = 0; i < 40 && /^(wait|press:)/.test(look); i++) { look = await run("false"); await page.waitForTimeout(25); }
  if (asked.includes("claim")) failures.push(`GOG ${name}: looking claimed the game`);
  for (let i = 0; i < 40 && /^(wait|press:)/.test(step); i++) { step = await run("true"); await page.waitForTimeout(25); }
  const told = await run('"describe"');
  if (step !== c.ends || String(asked) !== c.asked) failures.push(`GOG ${name}: ${look} > ${step} asking [${asked}]; expected ${c.ends} [${c.asked}]`);
  if (told.includes("secret")) failures.push(`GOG ${name}: tells the sign-in code`);
}));
await browser.close();
console.log(failures.length ? "FAILED\n- " + failures.join("\n- ") : `claim scripts ok, ${Object.keys(cases).length + Object.keys(gogCases).length} store situations`);
process.exit(failures.length ? 1 : 0);
