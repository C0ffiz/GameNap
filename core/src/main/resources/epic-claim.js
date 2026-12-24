// Runs inside an Epic Games Store page, once a second (Claimer.kt): answers what the page shows and,
// when `act` is true, presses the next button. See Shop.claimScript for the answers.
// Rules: only an order the store itself labels as free is confirmed; each button is pressed once
// (a second press during Epic's animations cancels the order); captchas, terms, age and PIN screens
// are never touched, they are the user's.
(act => {
  "use strict";
  // Epic follows the account's language even with ?lang=en-US
  const WORDS = {
    get: ["get", "obter", "obtener", "obtenir", "holen", "ottieni"],
    owned: ["in library", "na biblioteca", "en la biblioteca", "en biblioteca", "dans la bibliothèque", "in der bibliothek", "in bibliothek", "nella libreria"],
    loading: ["loading", "carregando", "cargando", "chargement", "wird geladen", "caricamento in corso"],
    free: ["add to library", "adicionar à biblioteca", "añadir a la biblioteca", "agregar a la biblioteca", "ajouter à la bibliothèque", "zur bibliothek hinzufügen", "aggiungi alla libreria"],
    accept: ["i accept", "i agree", "aceito", "acepto", "j'accepte", "ich akzeptiere", "accetto"],
    next: ["continue", "continuar", "continuer", "weiter", "continua"],
    total: ["total", "order total", "total do pedido", "total del pedido", "total de la commande", "gesamt", "gesamtbetrag", "totale"],
  };
  const PAID = /^((place|complete) (your )?order|pay\b.*|(complete |confirm )?purchase|buy\b.*|(fazer|finalizar|realizar|hacer) (o |el )?pedido|pagar\b.*|compr\S+\b.*|payer\b.*|passer (la )?commande|acheter\b.*|bezahlen\b.*|jetzt (be)?zahlen|(jetzt )?kaufen|bestellung .*|paga\b.*|acquista\b.*|effettua .*)$/;
  const DONE = /thanks for your order|it.?s all yours|has been added to your library|obrigado (pelo|por) seu pedido|é todo seu|gracias por tu pedido|merci pour (votre|ta) commande|danke für deine bestellung|grazie per (il tuo|l.)ordine/i;
  const FAILED = /an error (has )?occurred|failed to challenge captcha|ocorreu um erro|se ha producido un error|une erreur (s'est produite|est survenue)/i;
  const OTHER_DEVICE = /not supported|not compatible|incompatível|não é compatível|no (es )?compatible|non compatible|n'est pas compatible|nicht unterstützt|nicht kompatibel|non supportato|non è compatibile/i;
  const REGION = /unavailable in your (platform or )?region|indisponível no momento em sua plataforma ou região|no .{0,40}disponible.{0,20} en tu (plataforma o )?región|indisponible sur votre plateforme|in deiner region derzeit nicht|non è attualmente disponibile sulla tua/i;
  const NEEDS_BASE = /requires? .*base game|requer .*jogo base|requiere .*juego base/;

  const memory = window.__gamenap = window.__gamenap || { pressed: {} };
  const clean = text => (text || "").replace(/\s+/g, " ").trim().toLowerCase();
  const label = element => clean(element.textContent);
  const has = (words, element) => words.indexOf(label(element)) >= 0;
  const all = (root, selector) => Array.prototype.slice.call(root.querySelectorAll(selector));
  const usable = button => !button.disabled && button.getAttribute("aria-disabled") !== "true";
  const text = doc => doc.body ? doc.body.innerText || "" : "";

  function press(what, element) {
    if (!act) return "see:" + what;
    if (memory.pressed[what]) return "wait";
    memory.pressed[what] = Date.now();
    ["mousedown", "mouseup"].forEach(type => element.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true })));
    element.click();
    return "press:" + what;
  }

  /** The checkout is a frame of the same site inside the product page. */
  function checkouts() {
    if (/\/(purchase|checkout)(\/|$)/.test(location.pathname)) return [document];
    const frames = all(document, "iframe").map(frame => { try { return frame.contentDocument; } catch (e) { return null; } })
      .filter(doc => doc && doc.location && /^http/.test(doc.location.protocol) && doc.body);
    const exact = frames.filter(doc => /\/(purchase|checkout)(\/|$)/.test(doc.location.pathname));
    return exact.length ? exact : frames;
  }

  /** Stores preload an invisible captcha; only one that is on screen counts. */
  function captchaIn(doc) {
    const view = doc.defaultView || window;
    return all(doc, "iframe").some(frame => {
      if (!/captcha|talon|arkose/i.test(`${frame.src} ${frame.id} ${frame.title}`)) return false;
      const box = frame.getBoundingClientRect();
      if (box.width < 200 || box.height < 200 || box.bottom <= 0 || box.right <= 0 || box.top >= view.innerHeight || box.left >= view.innerWidth) return false;
      for (let e = frame; e && e.nodeType === 1; e = e.parentElement) {
        const style = view.getComputedStyle(e);
        if (style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity) < 0.1) return false;
      }
      return true;
    });
  }

  /** Any amount but zero beside "Total". */
  function costsMoney(doc) {
    return all(doc.body, "*").some(element => {
      if (element.children.length || /^(SCRIPT|STYLE|TEMPLATE|NOSCRIPT)$/.test(element.tagName) || WORDS.total.indexOf(label(element).replace(/:$/, "")) < 0) return false;
      let row = element.parentElement;
      for (let up = 0; row && up < 3; up++, row = row.parentElement) {
        const rest = label(row).replace(label(element), "").trim();
        if (rest) return /[1-9]/.test(rest);
      }
      return false;
    });
  }

  if (act === "describe") { // for the log: buttons that matter, never names, e-mails or addresses with queries
    const names = (root, selector) => all(root, selector).slice(0, 8).map(b => label(b).slice(0, 30) + (usable(b) ? "" : " (off)")).filter(Boolean).join(", ");
    const header = document.querySelector("egs-navigation");
    return [location.hostname + location.pathname, "signed in: " + (header ? header.getAttribute("isloggedin") : "?"), "buy: " + names(document, '[data-testid="purchase-cta-button"], button[class*="_sidebarBuyButton_"]')]
      .concat(all(document, '[role="dialog"], [aria-modal="true"]').slice(0, 2).map(d => "dialog: " + names(d, "button")))
      .concat(all(document, "iframe").slice(0, 6).map(frame => {
        let doc = null; try { doc = frame.contentDocument; } catch (e) { /* another site */ }
        const box = frame.getBoundingClientRect(), from = /^https?:\/\/[^/?#]+[^?#]*/.exec(frame.src || "");
        return `frame ${from ? from[0].replace("https://", "").slice(0, 60) : "-"} ${Math.round(box.width)}x${Math.round(box.height)}${doc && doc.body ? ": " + names(doc, "button") : ""}`;
      })).join("; ");
  }

  // ---- what is on the page, most decisive first
  if (/^\/id\/(login|register)/.test(location.pathname)) return "signed_out";
  if (/^just a moment/i.test(document.title.trim()) || document.querySelector(".cf_challenge_container, #challenge-form, #challenge-running")) return "user:security";
  if (!/(^|\.)epicgames\.com$/.test(location.hostname) || !document.body) return "wait";

  const orders = checkouts();
  const pages = orders.concat(orders.indexOf(document) < 0 ? [document] : []);
  const buy = all(document, '[data-testid="purchase-cta-button"], button[class*="_sidebarBuyButton_"]');
  const owned = buy.filter(b => has(WORDS.owned, b)).length;

  if (memory.pressed.get || orders.indexOf(document) >= 0) {
    if (pages.some(doc => DONE.test(text(doc))) || document.querySelector('[id^="launcher-onboard-"]') || owned > (memory.owned || 0)) return "done";
    if (pages.some(captchaIn)) { memory.captcha = Date.now(); return "user:captcha"; }
    if (memory.captcha) { // solved: Epic goes on by itself or wants the interrupted button again
      if (Date.now() - memory.captcha < 4000) return "wait";
      memory.captcha = 0; delete memory.pressed.order; delete memory.pressed.accept;
    }
    if (orders.some(doc => FAILED.test(text(doc)))) return "user:error";
  }

  // the free order: in the checkout frame, or in the quick dialog of the product page
  const dialogs = all(document, '[role="dialog"], [aria-modal="true"]');
  for (const place of orders.map(doc => doc.body).concat(dialogs)) {
    const doc = place.ownerDocument, buttons = all(place, "button");
    if (place.querySelector(".payment-pin-code")) return "user:pin";
    if (REGION.test(place.innerText || "")) return "unavailable";
    if (memory.pressed.order) {
      const accept = buttons.find(b => usable(b) && has(WORDS.accept, b));
      if (accept) return press("accept", accept);
    }
    const paid = buttons.find(b => PAID.test(label(b)));
    if (paid) return "hold:" + label(paid).slice(0, 40);
    const free = buttons.find(b => usable(b) && has(WORDS.free, b));
    if (free) return costsMoney({ body: place, defaultView: doc.defaultView }) ? "hold:total" : press("order", free);
    if (place.querySelector("input#agree")) return "user:terms";
    const next = OTHER_DEVICE.test(place.textContent) && buttons.find(b => usable(b) && has(WORDS.next, b));
    if (next) return press("continue", next); // "this device can't run it": fine, it's for the PC
  }
  if (orders.length && memory.pressed.get) return "wait";

  const gate = document.querySelector('section[data-testid="content-gate"]');
  if (gate) return REGION.test(gate.textContent) ? "unavailable" : /currently unavailable\.|indisponível no momento\./i.test(gate.textContent) ? "wait" : "user:age";
  const header = document.querySelector("egs-navigation");
  if (header && header.getAttribute("isloggedin") === "false") return "signed_out";
  if (memory.pressed.get) return "wait";

  const get = buy.find(b => usable(b) && has(WORDS.get, b));
  if (get) {
    if (!header || header.getAttribute("isloggedin") !== "true") return "wait"; // the page doesn't know who we are yet
    memory.owned = owned;
    return press("get", get);
  }
  if (owned) return "owned";
  const other = buy.map(label).find(l => l && WORDS.loading.indexOf(l) < 0);
  if (other) return NEEDS_BASE.test(other) ? "user:base_game" : "hold:" + other.slice(0, 40);
  return "wait";
})(__ACT__)
