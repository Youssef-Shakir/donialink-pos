package com.donialink.pos;

import android.content.Context;
import android.content.SharedPreferences;

/** All app settings, stored in SharedPreferences. */
public class Prefs {
    public static final String TYPE_USB = "usb", TYPE_NET = "net";

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (!sp.getBoolean("v06", false)) {
            // v0.6: back to RawBT-style printing (one GS v 0 command) for everyone.
            sp.edit().putString("imageMode", EscPos.MODE_RASTER).putBoolean("v06", true).apply();
        }
        if (!sp.getBoolean("v11", false)) {
            // 1.1: back to Auto (24-line GS v 0 strips, as RawBT sends them).
            sp.edit().putInt("band", -1).putBoolean("v11", true).apply();
        }
    }

    // Odoo connection
    public String server() { return sp.getString("server", ""); }   // https://shop.example.com
    public String db() { return sp.getString("db", ""); }
    public String login() { return sp.getString("login", ""); }
    public int configId() { return sp.getInt("configId", 0); }
    public String configName() { return sp.getString("configName", ""); }
    public String posUrl() { return sp.getString("posUrl", ""); }

    // Printer
    public String type() { return sp.getString("type", TYPE_USB); }
    public int usbVendor() { return sp.getInt("usbVendor", -1); }
    public int usbProduct() { return sp.getInt("usbProduct", -1); }
    public String usbName() { return sp.getString("usbName", ""); }
    public String ip() { return sp.getString("ip", ""); }
    public int port() { return sp.getInt("port", 9100); }
    public boolean cut() { return sp.getBoolean("cut", true); }
    public boolean drawer() { return sp.getBoolean("drawer", false); }
    public boolean autoPrint() { return sp.getBoolean("autoPrint", true); }
    public int speed() { return sp.getInt("speed", 1); } // 0 fast, 1 normal, 2 slow

    /** Darkness, dithering and image command for printing. */
    public EscPos.Look look() {
        EscPos.Look l = new EscPos.Look();
        l.darkness = sp.getInt("darkness", 1);
        l.dither = sp.getBoolean("dither", false);
        l.mode = sp.getString("imageMode", EscPos.MODE_RASTER);
        l.feed = sp.getInt("feed", 0);
        l.band = sp.getInt("band", -1);
        return l;
    }

    /** Printable width in dots: 576 (80 mm), 512 (80 mm, narrow head), 384 (58 mm) or a custom value. */
    public int paperDots() {
        if (sp.contains("paperDots")) return sp.getInt("paperDots", 576);
        return sp.getInt("paperMm", 80) == 58 ? 384 : 576; // v0.1 setting
    }

    public static final String ENGINE_AUTO = "auto", ENGINE_GECKO = "gecko", ENGINE_WEBVIEW = "webview";
    public String engine() { return sp.getString("engine", ENGINE_AUTO); }

    /**
     * Built-in engine (GeckoView) or the system WebView. Auto picks the built-in one when the
     * system WebView is older than Chrome 110, which can't run Odoo 18's POS.
     */
    public boolean useGecko(Context c) {
        String e = engine();
        if (ENGINE_GECKO.equals(e)) return true;
        if (ENGINE_WEBVIEW.equals(e)) return false;
        return webViewMajor(c) < 110;
    }

    static int webViewMajor(Context c) {
        try {
            return Integer.parseInt(SettingsActivity.webViewVersion(c).split("\\.")[0]);
        } catch (Exception e) {
            return 0;
        }
    }

    public SharedPreferences.Editor edit() { return sp.edit(); }

    /** The page the WebView opens: the chosen POS, or "" if not chosen yet. */
    public String startUrl() {
        if (server().isEmpty() || configId() == 0) return "";
        String u = posUrl();
        return u.isEmpty() ? server() + "/pos/ui?config_id=" + configId() : u;
    }
}
