// Talks to GeckoPosActivity over native messaging ("app").
// {id, cmd: "setCookie", url, name, value} -> sets the Odoo session cookie in the engine.
// {id, cmd: "pageEvent", name}             -> content.js fires that event on the POS page
//                                             (fails if the page doesn't handle it).
"use strict";

const pages = new Set(); // content.js ports (the open POS page)
const waiting = new Map(); // pageEvent id -> native port to answer

browser.runtime.onConnect.addListener((p) => {
  pages.add(p);
  p.onMessage.addListener((m) => {
    const port = waiting.get(m.id);
    if (!port) return;
    waiting.delete(m.id);
    port.postMessage(m);
  });
  p.onDisconnect.addListener(() => pages.delete(p));
});

function connect() {
  const port = browser.runtime.connectNative("app");
  port.onMessage.addListener(async (m) => {
    try {
      if (m.cmd === "setCookie") {
        await browser.cookies.set({
          url: m.url,
          name: m.name,
          value: m.value,
          path: "/",
          httpOnly: true,
          sameSite: "lax",
          expirationDate: Math.floor(Date.now() / 1000) + 7 * 24 * 3600,
        });
      } else if (m.cmd === "pageEvent") {
        if (pages.size === 0) throw new Error("POS page not open");
        waiting.set(m.id, port);
        for (const p of pages) p.postMessage(m);
        return; // content.js answers
      }
      port.postMessage({ id: m.id, ok: true });
    } catch (e) {
      port.postMessage({ id: m.id, ok: false, error: String(e) });
    }
  });
  // The app may not be listening yet right after start: try again.
  port.onDisconnect.addListener(() => setTimeout(connect, 1000));
}

connect();
