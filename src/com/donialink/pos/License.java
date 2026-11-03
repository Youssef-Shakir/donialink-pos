package com.donialink.pos;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * License and trial, managed by the DoniaLink platform (see docs/LICENSE_API.md).
 *
 * Without a license the app works, but receipts carry a "Yousif Shakir · donialink.com" footer,
 * and after the trial (7 days by default) printing stops (the POS keeps working). A license comes
 * from a code typed in the app, or from an access request (name + phone) granted on the platform.
 * A code works on one device at a time: entering it on another device moves it there, and the
 * previous device stops printing the next time it starts. The app checks in once each time it
 * starts, so a granted request turns on by itself and a revoked or moved license turns off. Without internet the last known state is kept for
 * the offline grace period (7 days by default).
 */
public class License {
    public static final String DEFAULT_SERVER = "https://app.donialink.com/api/pos/v1";
    public static final String BLOCKED = "The free trial has ended. Enter a license to print receipts.";
    public static final String FOOTER = "Yousif Shakir · donialink.com";

    static final String TAG = "DoniaLinkPOS";
    static final long DAY = 24 * 3600_000L;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static boolean checkedThisRun;

    public interface Listener { void changed(String what); } // "activated", "revoked", "moved", "rejected"

    public static class Result {
        public final String status, message;
        Result(String status, String message) { this.status = status; this.message = message; }
        public boolean ok() { return "active".equals(status); }
    }

    private final Context ctx;
    private final SharedPreferences sp;

    public License(Context c) {
        ctx = c.getApplicationContext();
        sp = ctx.getSharedPreferences("license", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (sp.getLong("trialStart", 0) == 0) sp.edit().putLong("trialStart", now).apply();
        // Clock turned back more than a day: don't let that stretch the trial.
        long seen = sp.getLong("lastSeen", 0);
        if (seen > 0 && now < seen - DAY) sp.edit().putBoolean("clockBack", true).apply();
        if (now > seen) sp.edit().putLong("lastSeen", now).apply();
    }

    // ---------- state ----------

    public String key() { return sp.getString("key", ""); }
    public String customer() { return sp.getString("customer", ""); }
    public long expiresAt() { return sp.getLong("expiresAt", 0); }   // 0 = never
    public String server() { return sp.getString("server", DEFAULT_SERVER); }
    public void setServer(String url) { sp.edit().putString("server", url.trim().isEmpty() ? DEFAULT_SERVER : url.trim()).apply(); }

    /** Access request waiting for approval: its id, or "" if none. */
    public String requestId() { return sp.getString("requestId", ""); }
    public String requestStatus() { return sp.getString("requestStatus", ""); } // pending / rejected
    public String requestMessage() { return sp.getString("requestMessage", ""); }

    /**
     * Active on this device, not past its end date, and confirmed by the platform within the
     * offline grace period.
     */
    public boolean licensed() {
        long now = System.currentTimeMillis();
        if (!"active".equals(sp.getString("status", "none"))) return false;
        if (!deviceId().equals(sp.getString("deviceId", ""))) return false; // data copied from another device
        if (expiresAt() > 0 && now >= expiresAt()) return false;
        return now - sp.getLong("lastOkAt", 0) < sp.getInt("graceDays", 7) * DAY;
    }

    public long trialEnds() {
        return sp.getLong("trialStart", System.currentTimeMillis()) + sp.getInt("trialDays", 7) * DAY;
    }

    public boolean inTrial() {
        return !sp.getBoolean("clockBack", false) && System.currentTimeMillis() < trialEnds();
    }

    public boolean canPrint() { return licensed() || inTrial(); }

    /** Receipts get the footer unless licensed. */
    public boolean footer() { return !licensed(); }

    public void countReceipt() {
        sp.edit().putInt("receipts", sp.getInt("receipts", 0) + 1).apply();
    }

    @SuppressLint("HardwareIds")
    public String deviceId() {
        String id = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        return id == null ? "unknown" : id;
    }

    // ---------- server calls (background thread) ----------

    /** Typing a code: binds it to this device. */
    public Result activate(String key) throws IOException {
        String k = key.trim().toUpperCase();
        JSONObject b = body();
        put(b, "license_key", k);
        JSONObject r = post("/license/activate", b);
        String status = r.optString("status", "invalid");
        if ("active".equals(status)) setActive(k, r);
        return new Result(status, r.optString("message", ""));
    }

    /** Asking for access without a code. The platform grants it later. */
    public Result requestAccess(String name, String phone, String shop, String note) throws IOException {
        JSONObject b = body();
        put(b, "name", name.trim());
        put(b, "phone", phone.trim());
        put(b, "shop_name", shop.trim());
        put(b, "note", note.trim());
        JSONObject r = post("/access/request", b);
        String status = r.optString("status", "error");
        if ("pending".equals(status) || "active".equals(status)) {
            sp.edit().putString("requestId", r.optString("request_id", ""))
                    .putString("requestStatus", "pending")
                    .putString("requestMessage", r.optString("message", ""))
                    .putString("requestName", name.trim())
                    .putString("requestPhone", phone.trim())
                    .apply();
        }
        return new Result(status, r.optString("message", ""));
    }

    /**
     * Once per app start: reports this device to the platform and applies the answer (trial start,
     * license granted / revoked / expired / moved, access request status). Nothing more while the
     * app runs, to keep the load on the platform low. No internet: nothing changes.
     */
    public void checkOnStart(final Listener listener) {
        if (checkedThisRun) return;
        checkedThisRun = true;
        new Thread(() -> {
            try {
                final String what = check();
                if (what != null && listener != null) main.post(() -> listener.changed(what));
            } catch (Exception e) {
                Log.i(TAG, "license check skipped: " + e.getMessage());
            }
        }).start();
    }

    /** The check itself (also used by "Check now"). Returns what changed, or null. */
    public String check() throws IOException {
        boolean wasLicensed = licensed();
        JSONObject b = body();
        put(b, "license_key", key());
        put(b, "request_id", requestId());
        put(b, "licensed", wasLicensed);
        put(b, "trial_ends_at", trialEnds() / 1000);
        put(b, "receipts_printed", sp.getInt("receipts", 0));
        JSONObject r = post("/device/check", b);
        long now = System.currentTimeMillis();

        SharedPreferences.Editor e = sp.edit()
                .putInt("receipts", 0)
                .putLong("lastCheckAt", now)
                .putInt("graceDays", r.optInt("offline_grace_days", 7));
        long trialStart = r.optLong("trial_started_at", 0) * 1000;
        if (trialStart > 0 && trialStart < sp.getLong("trialStart", now)) e.putLong("trialStart", trialStart);
        if (r.has("trial_days")) e.putInt("trialDays", r.optInt("trial_days", 7));
        e.apply();

        String what = null;
        JSONObject lic = r.optJSONObject("license");
        String status = lic == null ? "none" : lic.optString("status", "none");
        if ("active".equals(status)) {
            setActive(lic.optString("license_key", key()), lic);
            if (!wasLicensed) what = "activated";
        } else {
            sp.edit().putString("status", status).apply();
            if (wasLicensed) what = "moved".equals(status) ? "moved" : "revoked";
        }

        JSONObject req = r.optJSONObject("request");
        if (req != null) {
            String rs = req.optString("status", "");
            if ("granted".equals(rs) || "active".equals(status)) {
                sp.edit().remove("requestId").remove("requestStatus").remove("requestMessage").apply();
            } else {
                if ("rejected".equals(rs) && !"rejected".equals(requestStatus())) what = "rejected";
                sp.edit().putString("requestStatus", rs).putString("requestMessage", req.optString("message", "")).apply();
            }
        }
        return what;
    }

    private void setActive(String key, JSONObject r) {
        sp.edit().putString("key", key)
                .putString("status", "active")
                .putString("deviceId", deviceId())
                .putString("customer", r.optString("customer", ""))
                .putLong("expiresAt", r.isNull("expires_at") ? 0 : r.optLong("expires_at", 0) * 1000)
                .putLong("lastOkAt", System.currentTimeMillis())
                .apply();
    }

    private JSONObject body() {
        JSONObject b = new JSONObject();
        Prefs p = new Prefs(ctx);
        put(b, "device_id", deviceId());
        put(b, "device_name", Build.MANUFACTURER + " " + Build.MODEL);
        put(b, "android_version", Build.VERSION.RELEASE);
        put(b, "app_version", appVersion());
        put(b, "app_edition", BuildConfig.APP_EDITION);
        put(b, "odoo_server", p.server());
        put(b, "odoo_db", p.db());
        put(b, "pos_name", p.configName());
        return b;
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (Exception ignored) { }
    }

    private String appVersion() {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private JSONObject post(String path, JSONObject body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(server() + path).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes("UTF-8"));
            os.close();
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            String text = in == null ? "" : read(in);
            if (code >= 400) throw new IOException("License server answered HTTP " + code);
            try {
                return new JSONObject(text);
            } catch (Exception e) {
                throw new IOException("Unexpected answer from the license server");
            }
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }
}
