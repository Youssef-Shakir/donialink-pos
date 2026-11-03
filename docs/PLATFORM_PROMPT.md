# Platform update prompt — DoniaLink POS licensing

Paste everything below the line into Claude Code (or hand it to a developer) **inside the
app.donialink.com codebase**, together with `docs/LICENSE_API.md` from the DoniaLink POS repository
(it is the exact contract; attach it or paste it after this prompt).

---

We have an Android app, **DoniaLink POS** (opens a client's Odoo 18 POS and prints receipts to
ESC/POS printers). It is licensed per device through this platform, **app.donialink.com**. The app is
already built and expects the API described in the attached `LICENSE_API.md`. Please add licensing
for it to this platform.

**First**, look around this codebase: its framework, database/ORM, auth, admin area, how other
features are laid out, and how (if at all) it sends WhatsApp/SMS messages. Build everything in that
style. Tell me what you found and your plan before writing code, and ask if something important is
unclear.

### What to build

1. **Public JSON API** under `/api/pos/v1` (no login; the app calls it), exactly as in `LICENSE_API.md`:
   - `POST /device/check`: called once each time the app starts (never while it runs), so it's
     light; keep it fast anyway. Upsert the device (first seen, last seen,
     versions, Odoo server/db, POS name, licensed flag, trial end; **add** `receipts_printed` to a
     running total). Answer the trial start/length, `offline_grace_days`, the license **bound to this device_id** (active / revoked / expired, or moved / none for a
     key that now belongs to another device / isn't bound), and the status of the access request.
   - `POST /access/request`: customer's name, phone, optional shop name and note from the app.
     One open request per device (update it if it exists). Return `request_id`.
   - `POST /license/activate`: a typed code. **One device at a time, last one wins**: a valid code
     always activates and moves to this device (log the move); the previous device gets `moved` the
     next time its app starts. Otherwise `invalid` / `expired` / `revoked`.
   - Always HTTP 200 with a `status` for business results; 4xx/5xx only for real errors. Field names,
     values and units (Unix **seconds**) exactly as in the document; the app is already shipped.
   - Rate-limit `/license/activate` and `/access/request` per IP and device; log every activation attempt.
   - CSRF must not block these endpoints (they're called by the app, not a browser form).

2. **Data**: licenses, access requests, devices, activation log (fields in the document). Code
   format `DLP-XXXX-XXXX-XXXX` from `ABCDEFGHJKMNPQRSTUVWXYZ23456789`, secure random, unique.

3. **Admin screens** (for me, Yousif, and staff with the right permission):
   - **Access requests** list (newest first, pending on top): name, phone, shop, device, Odoo
     server/db/POS, date. Buttons:
     - **Grant**: optional end date; creates a code **already bound to the request's device**, marks
       the request granted, then **sends the code to the customer** (WhatsApp; if the platform has no
       WhatsApp integration, show a `https://wa.me/<number>?text=<message>` link/button, converting Iraqi
       numbers `07…` to `9647…`). Message: the code, that the device is already activated (restart
       the app if it still shows the trial), and that the code works on that one device only.
     - **Reject**: optional message shown to the customer in the app.
   - **Licenses**: create a code for a customer (name, phone, optional end date, note), and send it
     the same way; list with search; **Revoke**, **Unbind**, change end date; the code's device history (moves).
   - **Devices**: every device that checked in, with last seen, trial / licensed (and days left),
     receipts printed, app version and edition (online / offline), Odoo server/db/POS; counters at the top: devices seen in the
     last 24 h and 7 days (licensed vs trial), trials ending in the next 2 days.
   - Optional: notify me (however the platform notifies) when a new access request arrives.

4. **Settings**: trial days (default 7) and offline grace days (default 7), used in the API answers.

### Behaviour to respect (already built into the app)

- Without a license: 7-day trial with "Yousif Shakir · donialink.com" printed under every receipt;
  after that the POS still works but **printing stops** (captain/waiter tablets may never print).
- One code = one device at a time; entering it on another device moves it there. Revocation, end
  dates, moves and granted requests take effect the next time the device's app starts.
- The app's identity for a device is `device_id` (Android ID). Look licenses up by device.

### Done when

- The three endpoints answer exactly like the reference implementation
  (`tools/license_test_server.py` in the DoniaLink POS repo; its logic is the source of truth when in
  doubt) for: new device check, request → grant → next check returns active with the key, code
  activation, same code on a second device → active there and `moved` on the first at its next
  start, revoke → next check returns revoked, reject → next check returns rejected with the message.
- Automated tests cover those cases.
- The admin screens work and the code is sent to the customer's phone.
- It's deployed so `https://app.donialink.com/api/pos/v1/device/check` answers JSON.
