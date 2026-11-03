// Runs on the POS page: fires the events the donialink_pos_offline Odoo module listens to.
"use strict";

const port = browser.runtime.connect();
port.onMessage.addListener((m) => {
  if (m.cmd !== "pageEvent") return;
  if (!document.documentElement.hasAttribute("data-dl-offline")) {
    port.postMessage({ id: m.id, ok: false, error: "offline module not installed" });
    return;
  }
  window.dispatchEvent(new Event(m.name));
  port.postMessage({ id: m.id, ok: true });
});
