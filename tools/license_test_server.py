"""DoniaLink POS license server: reference implementation of docs/LICENSE_API.md.

Standard library only (SQLite file next to this script). Use it to test the app, or as the
model for the real endpoints on app.donialink.com.

    python license_test_server.py serve [--port 8787] [--trial-days 7] [--grace-days 7]

    python license_test_server.py requests                   # access requests from the app
    python license_test_server.py grant REQUEST_ID [--days 365]
    python license_test_server.py reject REQUEST_ID [--message "..."]

    python license_test_server.py create --customer "Cafe" [--phone 07..] [--days 365]
    python license_test_server.py list                       # licenses
    python license_test_server.py devices                    # every device that checked in
    python license_test_server.py reset KEY                  # unbind the code from its device
    python license_test_server.py revoke KEY
"""
import argparse
import json
import os
import re
import secrets
import sqlite3
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DB = os.path.join(os.path.dirname(os.path.abspath(__file__)), "licenses.sqlite3")
ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
PREFIX = "/api/pos/v1"
TRIAL_DAYS = 7
GRACE_DAYS = 7
COUNTRY_CODE = "964"  # phone numbers starting with 0 are Iraqi numbers for the WhatsApp link


def db():
    c = sqlite3.connect(DB)
    c.row_factory = sqlite3.Row
    c.executescript("""
        CREATE TABLE IF NOT EXISTS pos_license (
            key TEXT PRIMARY KEY, customer TEXT, phone TEXT, state TEXT DEFAULT 'active',
            expires_at INTEGER, device_id TEXT, device_name TEXT, android_version TEXT,
            app_version TEXT, app_edition TEXT, odoo_server TEXT, odoo_db TEXT, activated_at INTEGER,
            request_id TEXT, note TEXT);
        CREATE TABLE IF NOT EXISTS pos_access_request (
            id TEXT PRIMARY KEY, created_at INTEGER, device_id TEXT, name TEXT, phone TEXT,
            shop_name TEXT, note TEXT, device_name TEXT, app_edition TEXT, odoo_server TEXT, odoo_db TEXT,
            status TEXT DEFAULT 'pending', message TEXT DEFAULT '', license_key TEXT, decided_at INTEGER);
        CREATE TABLE IF NOT EXISTS pos_device (
            device_id TEXT PRIMARY KEY, first_seen INTEGER, last_seen INTEGER, device_name TEXT,
            android_version TEXT, app_version TEXT, app_edition TEXT, odoo_server TEXT, odoo_db TEXT, pos_name TEXT,
            licensed INTEGER, trial_ends_at INTEGER, receipts_total INTEGER DEFAULT 0,
            checks INTEGER DEFAULT 0);
        CREATE TABLE IF NOT EXISTS activation_log (
            at INTEGER, key TEXT, device_id TEXT, ip TEXT, result TEXT);
    """)
    for table in ("pos_license", "pos_access_request", "pos_device"):  # databases made before app_edition
        if "app_edition" not in [r["name"] for r in c.execute("PRAGMA table_info(%s)" % table)]:
            c.execute("ALTER TABLE %s ADD COLUMN app_edition TEXT" % table)
    return c


def new_key():
    return "DLP-" + "-".join("".join(secrets.choice(ALPHABET) for _ in range(4)) for _ in range(3))


def license_answer(row, now):
    """License row -> the "license" object the app expects."""
    if row["state"] == "revoked":
        return {"status": "revoked"}
    if row["expires_at"] and row["expires_at"] < now:
        return {"status": "expired"}
    return {"status": "active", "license_key": row["key"], "customer": row["customer"] or "",
            "expires_at": row["expires_at"]}


def touch_device(c, b, now, receipts=0, licensed=None, trial_ends=None):
    """Creates or updates the device row; returns its first_seen (= trial start)."""
    device = b.get("device_id")
    row = c.execute("SELECT first_seen FROM pos_device WHERE device_id=?", (device,)).fetchone()
    if not row:
        c.execute("INSERT INTO pos_device (device_id, first_seen, last_seen) VALUES (?,?,?)", (device, now, now))
        first = now
    else:
        first = row["first_seen"]
    c.execute("""UPDATE pos_device SET last_seen=?, device_name=?, android_version=?, app_version=?,
                 app_edition=?, odoo_server=?, odoo_db=?, pos_name=?, licensed=COALESCE(?, licensed),
                 trial_ends_at=COALESCE(?, trial_ends_at), receipts_total=receipts_total+?, checks=checks+1
                 WHERE device_id=?""",
              (now, b.get("device_name"), b.get("android_version"), b.get("app_version"), b.get("app_edition"),
               b.get("odoo_server"), b.get("odoo_db"), b.get("pos_name"), licensed, trial_ends, int(receipts or 0), device))
    return first


# ---------- endpoints ----------

def activate(b, ip):
    key = str(b.get("license_key", "")).strip().upper()
    device = str(b.get("device_id", "")).strip()
    now = int(time.time())
    with db() as c:
        touch_device(c, b, now)
        row = c.execute("SELECT * FROM pos_license WHERE key=?", (key,)).fetchone()
        if not row or not device:
            result = {"status": "invalid", "message": ""}
        else:
            result = license_answer(row, now)
            result.setdefault("message", "")
            if result["status"] == "active" and row["device_id"] != device:
                # One device at a time, last one wins: the code moves here. The previous device
                # learns at its next check (status "moved") and stops printing.
                c.execute("""UPDATE pos_license SET device_id=?, device_name=?, android_version=?, app_version=?,
                             app_edition=?, odoo_server=?, odoo_db=?, activated_at=? WHERE key=?""",
                          (device, b.get("device_name"), b.get("android_version"), b.get("app_version"),
                           b.get("app_edition"), b.get("odoo_server"), b.get("odoo_db"), now, key))
                if row["device_id"]:
                    result["message"] = ""
                    c.execute("INSERT INTO activation_log VALUES (?,?,?,?,?)",
                              (now, key, row["device_id"], ip, "moved to " + device))
        c.execute("INSERT INTO activation_log VALUES (?,?,?,?,?)", (now, key, device, ip, result["status"]))
    return result


def access_request(b):
    device = str(b.get("device_id", "")).strip()
    name, phone = str(b.get("name", "")).strip(), str(b.get("phone", "")).strip()
    if not device or not name or len(re.sub(r"\D", "", phone)) < 7:
        return {"status": "error", "message": "Name and phone number are required."}
    now = int(time.time())
    with db() as c:
        touch_device(c, b, now)
        if c.execute("SELECT 1 FROM pos_license WHERE device_id=? AND state='active'", (device,)).fetchone():
            return {"status": "active", "request_id": "", "message": "This device is already licensed."}
        old = c.execute("SELECT id FROM pos_access_request WHERE device_id=? AND status='pending'", (device,)).fetchone()
        if old:  # one open request per device: update it
            c.execute("""UPDATE pos_access_request SET name=?, phone=?, shop_name=COALESCE(NULLIF(?, ''), shop_name),
                         note=COALESCE(NULLIF(?, ''), note), app_edition=? WHERE id=?""",
                      (name, phone, b.get("shop_name"), b.get("note"), b.get("app_edition"), old["id"]))
            return {"status": "pending", "request_id": old["id"], "message": ""}
        rid = "REQ-" + secrets.token_hex(4).upper()
        c.execute("""INSERT INTO pos_access_request (id, created_at, device_id, name, phone, shop_name, note,
                     device_name, app_edition, odoo_server, odoo_db) VALUES (?,?,?,?,?,?,?,?,?,?,?)""",
                  (rid, now, device, name, phone, b.get("shop_name"), b.get("note"), b.get("device_name"),
                   b.get("app_edition"), b.get("odoo_server"), b.get("odoo_db")))
    return {"status": "pending", "request_id": rid, "message": ""}


def device_check(b):
    device = str(b.get("device_id", "")).strip()
    key = str(b.get("license_key", "")).strip().upper()
    rid = str(b.get("request_id", "")).strip()
    now = int(time.time())
    with db() as c:
        lic = None
        row = c.execute("SELECT * FROM pos_license WHERE device_id=? ORDER BY activated_at DESC", (device,)).fetchone()
        if row:
            lic = license_answer(row, now)
        elif key:
            other = c.execute("SELECT device_id FROM pos_license WHERE key=?", (key,)).fetchone()
            lic = {"status": "moved" if other and other["device_id"] else "none"}
        req = None
        if rid:
            r = c.execute("SELECT status, message FROM pos_access_request WHERE id=?", (rid,)).fetchone()
            req = {"status": r["status"], "message": r["message"] or ""} if r else {"status": "unknown", "message": ""}
        # The device's licensed flag comes from this answer, not from what the app believed.
        first = touch_device(c, b, now, b.get("receipts_printed", 0),
                             1 if lic and lic["status"] == "active" else 0, b.get("trial_ends_at"))
    return {"trial_started_at": first, "trial_days": TRIAL_DAYS, "offline_grace_days": GRACE_DAYS,
            "license": lic, "request": req}


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        except ValueError:
            return self.send(400, {"error": "bad json"})
        routes = {
            PREFIX + "/license/activate": lambda: activate(body, self.client_address[0]),
            PREFIX + "/access/request": lambda: access_request(body),
            PREFIX + "/device/check": lambda: device_check(body),
        }
        if self.path not in routes:
            return self.send(404, {"error": "not found"})
        self.send(200, routes[self.path]())

    def send(self, code, obj):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        print("%s %s" % (self.client_address[0], fmt % args), flush=True)


# ---------- admin commands ----------

def whatsapp_link(phone, key):
    digits = re.sub(r"\D", "", phone or "")
    if digits.startswith("00"):
        digits = digits[2:]
    elif digits.startswith("0"):
        digits = COUNTRY_CODE + digits[1:]
    text = ("Your DoniaLink POS license code: %s\n"
            "Your device is already activated; restart the app if it still shows the trial.\n"
            "Keep this code: it works on this one device only." % key)
    return "https://wa.me/%s?text=%s" % (digits, urllib.parse.quote(text))


def fmt_time(t):
    return time.strftime("%Y-%m-%d %H:%M", time.localtime(t)) if t else "-"


def main():
    global TRIAL_DAYS, GRACE_DAYS
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    sv = sub.add_parser("serve")
    sv.add_argument("--port", type=int, default=8787)
    sv.add_argument("--trial-days", type=int, default=7)
    sv.add_argument("--grace-days", type=int, default=7)
    sub.add_parser("requests")
    g = sub.add_parser("grant")
    g.add_argument("request_id")
    g.add_argument("--days", type=int, default=0, help="license length; 0 = no end date")
    rj = sub.add_parser("reject")
    rj.add_argument("request_id")
    rj.add_argument("--message", default="")
    cr = sub.add_parser("create")
    cr.add_argument("--customer", default="")
    cr.add_argument("--phone", default="")
    cr.add_argument("--days", type=int, default=0)
    sub.add_parser("list")
    sub.add_parser("devices")
    for name in ("reset", "revoke"):
        sub.add_parser(name).add_argument("key")
    a = p.parse_args()
    now = int(time.time())

    if a.cmd == "serve":
        TRIAL_DAYS, GRACE_DAYS = a.trial_days, a.grace_days
        db().close()
        print("License test server on port %d, base path %s" % (a.port, PREFIX), flush=True)
        ThreadingHTTPServer(("0.0.0.0", a.port), Handler).serve_forever()
    elif a.cmd == "requests":
        with db() as c:
            for r in c.execute("SELECT * FROM pos_access_request ORDER BY created_at DESC"):
                print("%s  %-8s %s  %s  %s  %s  device=%s  edition=%s  odoo=%s/%s" % (
                    r["id"], r["status"], fmt_time(r["created_at"]), r["name"], r["phone"], r["shop_name"] or "",
                    r["device_name"], r["app_edition"] or "-", r["odoo_server"] or "-", r["odoo_db"] or "-"))
    elif a.cmd == "grant":
        with db() as c:
            r = c.execute("SELECT * FROM pos_access_request WHERE id=?", (a.request_id.upper(),)).fetchone()
            if not r:
                raise SystemExit("no such request")
            key = new_key()
            expires = now + a.days * 86400 if a.days else None
            customer = r["shop_name"] or r["name"]
            # Bound to the requesting device right away: it activates at its next start.
            c.execute("""INSERT INTO pos_license (key, customer, phone, expires_at, device_id, device_name,
                         app_edition, odoo_server, odoo_db, activated_at, request_id) VALUES (?,?,?,?,?,?,?,?,?,?,?)""",
                      (key, customer, r["phone"], expires, r["device_id"], r["device_name"], r["app_edition"], r["odoo_server"],
                       r["odoo_db"], now, r["id"]))
            c.execute("UPDATE pos_access_request SET status='granted', license_key=?, decided_at=? WHERE id=?",
                      (key, now, r["id"]))
        print("Granted %s to %s (%s)\nCode: %s\nSend it: %s" % (r["id"], r["name"], r["phone"], key, whatsapp_link(r["phone"], key)))
    elif a.cmd == "reject":
        with db() as c:
            c.execute("UPDATE pos_access_request SET status='rejected', message=?, decided_at=? WHERE id=?",
                      (a.message, now, a.request_id.upper()))
        print("rejected")
    elif a.cmd == "create":
        key = new_key()
        expires = now + a.days * 86400 if a.days else None
        with db() as c:
            c.execute("INSERT INTO pos_license (key, customer, phone, expires_at) VALUES (?,?,?,?)",
                      (key, a.customer, a.phone, expires))
        print(key)
        if a.phone:
            print("Send it:", whatsapp_link(a.phone, key))
    elif a.cmd == "list":
        with db() as c:
            for r in c.execute("SELECT * FROM pos_license"):
                print("%s  %-7s %s  %s  until=%s  device=%s" % (r["key"], r["state"], r["customer"], r["phone"] or "",
                                                           fmt_time(r["expires_at"]), r["device_name"] or "-"))
    elif a.cmd == "devices":
        with db() as c:
            rows = c.execute("SELECT * FROM pos_device ORDER BY last_seen DESC").fetchall()
        day = [r for r in rows if r["last_seen"] > now - 86400]
        week = [r for r in rows if r["last_seen"] > now - 7 * 86400]
        print("devices: %d   seen in 24 h: %d (licensed %d, trial %d)   seen in 7 days: %d" % (
            len(rows), len(day), sum(1 for r in day if r["licensed"]), sum(1 for r in day if not r["licensed"]), len(week)))
        for r in rows:
            state = "licensed" if r["licensed"] else ("trial until %s" % fmt_time(r["trial_ends_at"]))
            print("%s  %-24s last=%s  %s  receipts=%d  app=%s (%s)  odoo=%s/%s" % (
                r["device_id"], r["device_name"], fmt_time(r["last_seen"]), state, r["receipts_total"],
                r["app_version"], r["app_edition"] or "-", r["odoo_server"] or "-", r["odoo_db"] or "-"))
    elif a.cmd == "reset":
        with db() as c:
            c.execute("UPDATE pos_license SET device_id=NULL, activated_at=NULL WHERE key=?", (a.key.upper(),))
        print("device unbound: that device loses the license the next time its app starts")
    elif a.cmd == "revoke":
        with db() as c:
            c.execute("UPDATE pos_license SET state='revoked' WHERE key=?", (a.key.upper(),))
        print("revoked: the device loses the license the next time its app starts")


if __name__ == "__main__":
    main()
