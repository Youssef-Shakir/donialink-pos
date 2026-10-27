package com.donialink.pos;

import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Small JSON-RPC client for Odoo. Uses the WebView's cookie store, so after login()
 * the WebView is logged in too. Call from a background thread.
 */
public class OdooApi {
    public static class OdooException extends IOException {
        OdooException(String msg) { super(msg); }
    }

    public static class PosConfig {
        public final int id;
        public final String name, state;
        PosConfig(int id, String name, String state) { this.id = id; this.name = name; this.state = state; }
    }

    private final String base; // e.g. https://shop.example.com (no trailing slash)

    public OdooApi(String base) {
        this.base = base;
    }

    /** Turns what the user typed into a server address: adds https://, drops any path. */
    public static String normalize(String typed) {
        String u = typed.trim();
        if (u.isEmpty()) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        int slash = u.indexOf('/', u.indexOf("//") + 2);
        return slash < 0 ? u : u.substring(0, slash);
    }

    /** Databases on the server, or null if the server hides the list. */
    public List<String> databases() throws IOException {
        Object r;
        try {
            r = call("/web/database/list", new JSONObject());
        } catch (OdooException e) {
            return null; // list_db = False on the server
        }
        List<String> out = new ArrayList<>();
        JSONArray a = (JSONArray) r;
        for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    public void login(String db, String login, String password) throws IOException {
        JSONObject p = new JSONObject();
        try {
            p.put("db", db);
            p.put("login", login);
            p.put("password", password);
        } catch (Exception ignored) { }
        Object r;
        try {
            r = call("/web/session/authenticate", p);
        } catch (OdooException e) {
            String m = e.getMessage();
            if (m != null && m.toLowerCase().contains("access denied")) throw new OdooException("Wrong email or password");
            throw e;
        }
        if (!(r instanceof JSONObject) || ((JSONObject) r).isNull("uid") || ((JSONObject) r).opt("uid") instanceof Boolean) {
            throw new OdooException("Login failed (two-factor login is not supported in this app yet)");
        }
    }

    /** True if the WebView's cookies hold a logged-in session. */
    public boolean loggedIn() {
        try {
            Object r = call("/web/session/get_session_info", new JSONObject());
            return r instanceof JSONObject && ((JSONObject) r).optInt("uid", 0) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    public void logout() {
        try { call("/web/session/destroy", new JSONObject()); } catch (IOException ignored) { }
    }

    public List<PosConfig> posConfigs() throws IOException {
        JSONObject kw = new JSONObject();
        try {
            kw.put("fields", new JSONArray().put("name").put("current_session_state"));
            kw.put("order", "name");
        } catch (Exception ignored) { }
        JSONArray rows = (JSONArray) callKw("pos.config", "search_read", new JSONArray().put(new JSONArray()), kw);
        List<PosConfig> out = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject o = rows.optJSONObject(i);
            String state = o.optString("current_session_state", "");
            if ("false".equals(state)) state = "";
            out.add(new PosConfig(o.optInt("id"), o.optString("name"), state));
        }
        return out;
    }

    /** Opens (or creates) the POS session for this config; returns the full URL to load. */
    public String openPos(int configId) throws IOException {
        Object r = callKw("pos.config", "open_ui", new JSONArray().put(new JSONArray().put(configId)), new JSONObject());
        String url = r instanceof JSONObject ? ((JSONObject) r).optString("url", "") : "";
        if (url.isEmpty()) url = "/pos/ui?config_id=" + configId;
        return url.startsWith("http") ? url : base + url;
    }

    private Object callKw(String model, String method, JSONArray args, JSONObject kwargs) throws IOException {
        JSONObject p = new JSONObject();
        try {
            p.put("model", model);
            p.put("method", method);
            p.put("args", args);
            p.put("kwargs", kwargs);
        } catch (Exception ignored) { }
        return call("/web/dataset/call_kw/" + model + "/" + method, p);
    }

    private Object call(String path, JSONObject params) throws IOException {
        String body;
        try {
            body = new JSONObject().put("jsonrpc", "2.0").put("method", "call").put("id", 1).put("params", params).toString();
        } catch (Exception e) {
            throw new IOException(e);
        }
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        CookieManager cm = CookieManager.getInstance();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Content-Type", "application/json");
            String cookie = cm.getCookie(base);
            if (cookie != null) c.setRequestProperty("Cookie", cookie);
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();

            int code = c.getResponseCode();
            for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                if (h.getKey() != null && h.getKey().equalsIgnoreCase("Set-Cookie")) {
                    for (String v : h.getValue()) cm.setCookie(base, v);
                }
            }
            cm.flush();
            if (code == 404) throw new OdooException("This doesn't look like an Odoo server (" + base + ")");
            if (code >= 300) throw new IOException("Server answered HTTP " + code);

            JSONObject res = new JSONObject(read(c.getInputStream()));
            if (res.has("error")) {
                JSONObject err = res.getJSONObject("error");
                JSONObject data = err.optJSONObject("data");
                String msg = data != null ? data.optString("message", "") : "";
                if (msg.isEmpty()) msg = err.optString("message", "Odoo error");
                throw new OdooException(msg);
            }
            return res.opt("result");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Unexpected answer from the server: " + e.getMessage());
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
