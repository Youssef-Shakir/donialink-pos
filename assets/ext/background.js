// Talks to GeckoPosActivity over native messaging ("app").
// {id, cmd: "setCookie", url, name, value} -> sets the Odoo session cookie in the engine.
"use strict";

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
