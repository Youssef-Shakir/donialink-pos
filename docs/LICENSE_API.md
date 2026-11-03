# DoniaLink POS — License API (for app.donialink.com)

What the DoniaLink POS Android app expects from the DoniaLink platform. Implement these three
endpoints on `app.donialink.com` and the app works with it unchanged. A complete working reference
(Python, SQLite, standard library only) is [`tools/license_test_server.py`](../tools/license_test_server.py).
A ready-to-use brief for building it is [`PLATFORM_PROMPT.md`](PLATFORM_PROMPT.md).

## How the app behaves

| State | What happens |
|---|---|
| No license, trial running (first 7 days) | Everything works. Every receipt gets a footer: **Yousif Shakir · donialink.com**. |
| No license, trial over / license expired or revoked | The POS keeps working (it may be a captain/waiter tablet). **Printing just stops**: receipts are skipped, with one short notice per app start. |
| Licensed | Receipts print without the footer. |

How a device gets a license:

1. **Request access** (no code): the customer enters name, phone and optionally the shop name in the
   app → `POST /access/request`. You see the request on the platform and **grant** it: the platform
   creates a code **already bound to that device** and sends the code to the customer (e.g. WhatsApp).
   The app picks the license up by itself the next time it starts (`/device/check`); the customer
   doesn't have to type anything.
2. **Code**: you create a code on the platform and give it to the customer, who types it in the app
   → `POST /license/activate`.

Rules:

- **One device at a time, last one wins.** A code belongs to one device. Entering it on another
  device always works (if valid) and moves it there; the previous device gets `moved` at its next
  check and stops printing. Simple on purpose: after a move both devices may print until the old
  one's app is restarted.
- **Checked once each time the app starts** (`POST /device/check`), nothing while it runs, to keep
  the load on the platform low. Revoking, expiring or moving a license, or granting a request,
  takes effect the next time that device's app starts. The same call reports usage (last seen,
  receipts printed, trial/licensed) so the platform knows which devices are active.
- **No internet:** the app keeps the last known state for `offline_grace_days` (7) since the last
  successful check; after that a licensed device is treated as unlicensed until it can check again.
- The trial start is the first time the platform saw the device, so reinstalling the app doesn't
  restart it.

## Base URL

```
https://app.donialink.com/api/pos/v1
```

(For testing, the app can be pointed at another server: long-press the "License" title in the app.)

All requests are `POST`, `Content-Type: application/json`; all answers are JSON.
**Answer HTTP 200 for every business result** and put the result in `status`. Use HTTP 4xx/5xx only
for real errors; the app then shows "Can't reach DoniaLink" (or, for the start-up check, silently
keeps its last state).

### Fields the app sends with every request

| Field | Example | Notes |
|---|---|---|
| `device_id` | `"9f3c2a71b0e84d12"` | Android ID. Same across app reinstalls; changes after a factory reset. **The device's identity.** |
| `device_name` | `"SUNMI V2s"` | Manufacturer + model. |
| `android_version` | `"7.1.2"` | |
| `app_version` | `"1.4"` | The offline APK adds `-offline`, e.g. `"1.4-offline"`. |
| `app_edition` | `"online"` | Which APK is installed: `online` or `offline`. |
| `odoo_server` | `"https://shop.example.com"` | Empty until the user logs in to Odoo in the app. |
| `odoo_db` | `"shop"` | |
| `pos_name` | `"Main Bar"` | The Odoo point of sale opened on this device. |

## 1. `POST /device/check` — once per app start

**Request** (common fields plus):

| Field | Example | Notes |
|---|---|---|
| `license_key` | `"DLP-7K3M-Q9TX-4HRW"` or `""` | The code the app holds, if any. |
| `request_id` | `"REQ-1A2B3C4D"` or `""` | Its open access request, if any. |
| `licensed` | `true` | What the app currently believes. |
| `trial_ends_at` | `1793664000` | Unix seconds. |
| `receipts_printed` | `37` | Receipts printed since the previous successful check. **Add** to a running total. |

**Answer**

```json
{
  "trial_started_at": 1793059200,
  "trial_days": 7,
  "offline_grace_days": 7,
  "license": {
    "status": "active",
    "license_key": "DLP-7K3M-Q9TX-4HRW",
    "customer": "Cafe Baghdad",
    "expires_at": null
  },
  "request": { "status": "granted", "message": "" }
}
```

| Field | Meaning |
|---|---|
| `trial_started_at` | Unix seconds when this `device_id` was **first seen** (save on first contact, never change). |
| `trial_days` | Trial length. |
| `offline_grace_days` | How long the app may stay licensed without a successful check. |
| `license` | The license **bound to this device_id** (look it up by device, not by the key the app sent). `null` if none. |
| `license.status` | `active`, `revoked`, `expired`, or, if the app sent a key that isn't bound to it, `moved` (the code now belongs to another device) / `none` (not bound / unknown). Anything but `active` turns the license off in the app. |
| `license.license_key` | Needed when the license came from a granted request: the app stores it and shows it. |
| `license.expires_at` | Unix seconds or `null`. The app also checks this date locally. |
| `request` | Only if the app sent `request_id`: `{status: pending | granted | rejected | unknown, message}`. `message` is shown to the customer when rejected (may be Arabic). |

**Server steps:** upsert the device (first_seen, last_seen, versions, Odoo server/db, POS name,
licensed flag, trial end, add `receipts_printed`, count checks) → find the license by `device_id` →
look up the request → answer.

## 2. `POST /access/request` — "Request access" in the app

**Request** (common fields plus):

| Field | Example |
|---|---|
| `name` | `"Ahmed Ali"` (required) |
| `phone` | `"07701234567"` (required, at least 7 digits) |
| `shop_name` | `"Cafe Baghdad"` (optional) |
| `note` | `""` (optional) |

**Answer**

```json
{ "status": "pending", "request_id": "REQ-1A2B3C4D", "message": "" }
```

- One open request per device: if the device already has a `pending` request, update its details and return the same `request_id`.
- Device already has an active license → `{"status": "active", "request_id": "", "message": "This device is already licensed."}`.
- Missing name/phone → `{"status": "error", "message": "Name and phone number are required."}` (shown to the customer).

## 3. `POST /license/activate` — typing a code

**Request** (common fields plus) `license_key`, trimmed and upper-cased by the app.

**Answer**

```json
{ "status": "active", "customer": "Cafe Baghdad", "expires_at": null, "message": "" }
```

| `status` | When |
|---|---|
| `active` | Code now belongs to this device. If it belonged to another device it **moves here** (log it); that device gets `moved` the next time its app starts. |
| `invalid` | Code doesn't exist. |
| `expired` | Past `expires_at`. |
| `revoked` | Cancelled on the platform. |

If `message` isn't empty the app shows it as is, otherwise its own text for the status.
Log every attempt (code, device, IP, result) and rate-limit per IP and device (e.g. 10/hour).

## Admin actions on the platform

| Action | Effect |
|---|---|
| **Grant request** | Create a code (format below) with customer = shop name or name, phone, optional end date, **bound to the request's device_id**; mark the request `granted`; send the code to the customer (WhatsApp/SMS). The device activates the next time its app starts (tell the customer to restart it). |
| **Reject request** | Mark `rejected` with an optional message; the app shows it the next time it starts. |
| **Create code** | Unbound code for a customer who will type it in. |
| **Revoke** | `state = revoked`: the device loses the license the next time its app starts. |
| **Unbind** | Clear `device_id` on the code: that device loses it the next time its app starts. (Not needed to move a code: the customer just enters it on the new device.) |
| **Change end date** | Applies the next time the device's app starts. |
| **Code history** | From the activation log: which devices used the code and when it moved. |
| **Devices** | All devices with last seen, trial/licensed, receipts printed, Odoo server/db/POS: shows active trials (last seen in 24 h / 7 days), trials about to end (sales calls), inactive licenses. |

## Data model

**pos_license**: `key` (unique), `customer`, `phone`, `state` (active/revoked), `expires_at`, `device_id`
(nullable), `device_name`, `android_version`, `app_version`, `app_edition`, `odoo_server`, `odoo_db`, `activated_at`,
`request_id`, `note`.

**pos_access_request**: `id` (`REQ-` + 8 hex), `created_at`, `device_id`, `name`, `phone`, `shop_name`,
`note`, `device_name`, `app_edition`, `odoo_server`, `odoo_db`, `status` (pending/granted/rejected), `message`,
`license_key`, `decided_at`.

**pos_device**: `device_id` (primary key), `first_seen`, `last_seen`, `device_name`, `android_version`,
`app_version`, `app_edition`, `odoo_server`, `odoo_db`, `pos_name`, `licensed`, `trial_ends_at`, `receipts_total`, `checks`.

**activation_log**: `at`, `key`, `device_id`, `ip`, `result`.

## Key format

`DLP-XXXX-XXXX-XXXX` from `ABCDEFGHJKMNPQRSTUVWXYZ23456789` (no 0/O, 1/I/L), secure random:

```python
import secrets
A = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
key = "DLP-" + "-".join("".join(secrets.choice(A) for _ in range(4)) for _ in range(3))
```

WhatsApp link for sending a code to an Iraqi number `07XXXXXXXXX`: `https://wa.me/9647XXXXXXXXX?text=<url-encoded message>`.

## Security notes

- HTTPS only. Rate-limit `/license/activate` and `/access/request`.
- The app ties the license to its `device_id` and disables Android backups, so copying app data to
  another device doesn't carry the license; the server only answers `active` for the code's current device.

## Testing without the platform

```bash
python tools/license_test_server.py serve --port 8787
python tools/license_test_server.py requests
python tools/license_test_server.py grant REQ-XXXXXXXX
python tools/license_test_server.py devices
```

In the app: Printer settings → **License…** → long-press **License** → set
`http://<this PC's IP>:8787/api/pos/v1`.
