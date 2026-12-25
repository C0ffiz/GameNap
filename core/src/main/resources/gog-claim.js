// Runs inside gog.com, once a second (Claimer.kt). GOG's giveaway button makes two requests: whether this
// account has the game, and the claim itself, which can't cost anything. See Shop.claimScript for the answers.
(act => {
  "use strict";
  const memory = window.__gamenap = window.__gamenap || {};
  const host = location.hostname;
  if (act === "describe") return `${host}${location.pathname}; status: ${memory.status || "-"}; claim: ${memory.claim || "-"} ${(memory.claimBody || "").slice(0, 80)}`;
  if (/^just a moment/i.test(document.title.trim())) return "user:security";
  if (host === "login.gog.com" || host === "auth.gog.com") return "signed_out";
  if (host === "embed.gog.com") { // where the sign-in page ends
    if (!memory.moved) { memory.moved = true; location.replace("https://www.gog.com/en/#giveaway"); }
    return "wait";
  }
  if (host !== "www.gog.com") return "wait";

  function ask(what, path) {
    memory[what] = "asking"; memory.at = Date.now();
    fetch(path, { credentials: "include", headers: { Accept: "application/json" } })
      .then(answer => answer.text().then(text => { memory[what + "Body"] = text.trim(); memory[what] = answer.status; }), () => { memory[what] = "network"; });
  }
  const again = () => { if (Date.now() - memory.at > 3000) { delete memory.status; delete memory.claim; } }; // the user may have signed in meanwhile
  const signedOut = () => { memory.signedOut = true; again(); return "signed_out"; };
  const waiting = () => memory.signedOut ? "signed_out" : "wait"; // no other answer while asking again

  if (memory.claim === undefined) {
    if (memory.status === undefined) ask("status", "/giveaway/status");
    if (memory.status === 401 || memory.status === 403) return signedOut();
    if (memory.status === 404) return "gone";
    if (memory.status !== 200) { if (memory.status !== "asking") again(); return waiting(); }
    memory.signedOut = false;
    if (/"isClaimed"\s*:\s*true/.test(memory.statusBody)) return "owned";
    if (!act) return "see:claim";
    ask("claim", "/giveaway/claim");
    return "press:claim";
  }
  if (memory.claim === "asking") return "wait";
  if (memory.claim === 401 || memory.claim === 403) return signedOut();
  if (/already\s+claimed/i.test(memory.claimBody)) return "owned";
  if (/ended/i.test(memory.claimBody)) return "gone";
  // it answers 201 to a new claim (seen on 2026-12-25)
  return memory.claim >= 200 && memory.claim < 300 && /^(\{\s*\}|\[\s*\]|)$/.test(memory.claimBody) ? "done" : "user:error";
})(__ACT__)
