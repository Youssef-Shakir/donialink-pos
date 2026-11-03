package com.donialink.pos;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PermissionDelegate;
import org.mozilla.geckoview.GeckoSession.PromptDelegate;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The POS screen on the app's own browser engine (GeckoView, Firefox 144), for devices whose
 * system WebView is too old for Odoo 18. Receipts: Odoo calls window.print(), Gecko hands us a
 * PDF of the receipt, PdfReceipt turns it into an image, Printer sends it as ESC/POS.
 */
public class GeckoPosActivity extends Activity {
    static final String TAG = "DoniaLinkPOS";
    static final String EXT_ID = "pos@donialink.com";
    static final int REQ_FILE = 10, REQ_PERMS = 11, REQ_LOGIN = 12;

    // One engine per app process.
    private static GeckoRuntime runtime;
    private static WebExtension.Port extPort;
    private static final List<JSONObject> extQueue = new ArrayList<>();
    private static final Map<Integer, GeckoResult<Boolean>> extPending = new HashMap<>();
    private static int extNextId = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private GeckoView view;
    private GeckoSession session;
    private Prefs prefs;
    private String loadedUrl = "";
    private boolean canGoBack, loginOpen, triedCookieSync;
    private PromptDelegate.FilePrompt filePrompt;
    private GeckoResult<PromptDelegate.PromptResponse> fileResult;
    private PermissionDelegate.Callback permCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.NAVY);
        prefs = new Prefs(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        view = new GeckoView(this);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));
        root.addView(Ui.gearButton(this, new Runnable() {
            @Override public void run() { showMenu(); }
        }));
        setContentView(root);

        session = new GeckoSession(new GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .useTrackingProtection(false)
                .build());
        setupDelegates();
        session.open(runtime(this));
        view.setSession(session);
    }

    // ---------- engine ----------

    static synchronized GeckoRuntime runtime(Context c) {
        if (runtime != null) return runtime;
        GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                .configFilePath(writeConfig(c))
                .consoleOutput(false)
                .build();
        runtime = GeckoRuntime.create(c.getApplicationContext(), settings);
        runtime.getWebExtensionController()
                .ensureBuiltIn("resource://android/assets/ext/", EXT_ID)
                .accept(ext -> ext.setMessageDelegate(new WebExtension.MessageDelegate() {
                    @Override public void onConnect(WebExtension.Port port) {
                        extPort = port;
                        port.setDelegate(new WebExtension.PortDelegate() {
                            @Override public void onPortMessage(Object message, WebExtension.Port p) {
                                onExtMessage(message);
                            }

                            @Override public void onDisconnect(WebExtension.Port p) {
                                if (extPort == p) extPort = null;
                            }
                        });
                        flushExt();
                    }
                }, "app"), e -> Log.e(TAG, "bridge extension failed", e));
        return runtime;
    }

    /** Firefox preferences: no header/footer on printed receipts. */
    static String writeConfig(Context c) {
        File f = new File(c.getFilesDir(), "geckoview-config.yaml");
        String yaml = "prefs:\n"
                + "  print.print_headerleft: \"\"\n"
                + "  print.print_headercenter: \"\"\n"
                + "  print.print_headerright: \"\"\n"
                + "  print.print_footerleft: \"\"\n"
                + "  print.print_footercenter: \"\"\n"
                + "  print.print_footerright: \"\"\n";
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(yaml.getBytes("UTF-8"));
            out.close();
        } catch (Exception e) {
            Log.w(TAG, "config not written", e);
        }
        return f.getAbsolutePath();
    }

    /** Sends a command to the bridge extension; the result completes when it answers. */
    static synchronized GeckoResult<Boolean> sendExt(JSONObject msg) {
        GeckoResult<Boolean> r = new GeckoResult<>();
        int id = extNextId++;
        try { msg.put("id", id); } catch (Exception ignored) { }
        extPending.put(id, r);
        extQueue.add(msg);
        flushExt();
        return r;
    }

    private static synchronized void flushExt() {
        if (extPort == null) return;
        for (JSONObject m : extQueue) extPort.postMessage(m);
        extQueue.clear();
    }

    private static synchronized void onExtMessage(Object message) {
        if (!(message instanceof JSONObject)) return;
        JSONObject m = (JSONObject) message;
        GeckoResult<Boolean> r = extPending.remove(m.optInt("id"));
        if (r == null) return;
        if (m.optBoolean("ok")) r.complete(true);
        else r.completeExceptionally(new Exception(m.optString("error", "bridge error")));
    }

    /**
     * Copies the Odoo login made by the app's login screen (kept in Android's cookie store)
     * into the engine, so the POS opens logged in.
     */
    private GeckoResult<Boolean> syncSession() {
        String server = prefs.server();
        String cookies = CookieManager.getInstance().getCookie(server);
        String sid = null;
        if (cookies != null) {
            for (String part : cookies.split(";")) {
                String p = part.trim();
                if (p.startsWith("session_id=")) sid = p.substring(11);
            }
        }
        if (sid == null || sid.isEmpty()) return GeckoResult.fromValue(false);
        JSONObject m = new JSONObject();
        try {
            m.put("cmd", "setCookie");
            m.put("url", server + "/");
            m.put("name", "session_id");
            m.put("value", sid);
        } catch (Exception ignored) { }
        return sendExt(m);
    }

    // ---------- lifecycle ----------

    @Override
    protected void onResume() {
        super.onResume();
        new License(this).checkOnStart(what -> LicenseNotice.show(this, what));
        if (loginOpen) return;
        String start = prefs.startUrl();
        if (start.isEmpty()) {
            openLogin(prefs.server().isEmpty() ? LoginActivity.STEP_SERVER : LoginActivity.STEP_POS);
        } else if (!start.equals(loadedUrl)) {
            loadPos(true);
        }
    }

    @Override
    protected void onDestroy() {
        if (session != null) session.close();
        super.onDestroy();
    }

    private void loadPos(boolean syncFirst) {
        loadedUrl = prefs.startUrl();
        if (!syncFirst) { session.loadUri(loadedUrl); return; }
        syncSession().accept(ok -> ui.post(() -> session.loadUri(loadedUrl)),
                e -> ui.post(() -> session.loadUri(loadedUrl)));
    }

    private void openLogin(String step) {
        if (loginOpen) return;
        loginOpen = true;
        startActivityForResult(new Intent(this, LoginActivity.class).putExtra(LoginActivity.EXTRA_STEP, step), REQ_LOGIN);
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == REQ_LOGIN) {
            loginOpen = false;
            triedCookieSync = false;
            if (result == RESULT_OK) loadPos(true);
            else if (prefs.startUrl().isEmpty()) finish();
            else loadPos(true);
            return;
        }
        if (code == REQ_FILE && fileResult != null) {
            List<Uri> uris = new ArrayList<>();
            if (result == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
            }
            if (uris.isEmpty()) fileResult.complete(filePrompt.dismiss());
            else fileResult.complete(filePrompt.confirm(this, uris.toArray(new Uri[0])));
            fileResult = null;
            filePrompt = null;
            return;
        }
        super.onActivityResult(code, result, data);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERMS && permCallback != null) {
            boolean all = results.length > 0;
            for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) all = false;
            if (all) permCallback.grant(); else permCallback.reject();
            permCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (canGoBack) { session.goBack(); return; }
        showMenu();
    }

    // ---------- delegates ----------

    private void setupDelegates() {
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override public void onCanGoBack(GeckoSession s, boolean can) { canGoBack = can; }

            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest req) {
                Uri uri = Uri.parse(req.uri);
                String scheme = uri.getScheme() == null ? "" : uri.getScheme();
                if (!scheme.equals("http") && !scheme.equals("https")) {
                    if (scheme.equals("about") || scheme.equals("data") || scheme.equals("blob")
                            || scheme.equals("resource") || scheme.equals("moz-extension")) return GeckoResult.allow();
                    openExternal(uri);
                    return GeckoResult.deny();
                }
                Uri home = Uri.parse(prefs.server());
                if (uri.getHost() == null || !uri.getHost().equalsIgnoreCase(home.getHost())) {
                    openExternal(uri);
                    return GeckoResult.deny();
                }
                if (leftPos(uri)) return GeckoResult.deny();
                if (req.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    s.loadUri(req.uri); // keep Odoo pages in this window
                    return GeckoResult.deny();
                }
                return GeckoResult.allow();
            }

            @Override
            public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String uri) {
                return null; // handled in onLoadRequest
            }

            @Override
            public GeckoResult<String> onLoadError(GeckoSession s, String uri, WebRequestError error) {
                if (error.category == WebRequestError.ERROR_CATEGORY_NETWORK) {
                    ui.post(() -> Ui.serverUnreachable(GeckoPosActivity.this, "error " + error.code, () -> loadPos(true)));
                }
                return null; // engine's own error page behind the dialog
            }
        });

        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override public void onPageStart(GeckoSession s, String url) {
                if (url.contains("/pos/")) triedCookieSync = false;
            }
        });

        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override public void onExternalResponse(GeckoSession s, WebResponse response) {
                saveDownload(response);
            }

            @Override public void onCrash(GeckoSession s) { restartSession(); }

            @Override public void onKill(GeckoSession s) { restartSession(); }
        });

        session.setPrintDelegate(new GeckoSession.PrintDelegate() {
            @Override public GeckoResult<Boolean> onPrintWithStatus(InputStream pdf) {
                handlePrint(pdf);
                return GeckoResult.fromValue(true);
            }
        });

        session.setPermissionDelegate(new PermissionDelegate() {
            @Override
            public void onAndroidPermissionsRequest(GeckoSession s, String[] perms, Callback cb) {
                if (perms == null || perms.length == 0 || Build.VERSION.SDK_INT < 23) { cb.grant(); return; }
                permCallback = cb;
                requestPermissions(perms, REQ_PERMS);
            }

            @Override
            public GeckoResult<Integer> onContentPermissionRequest(GeckoSession s, ContentPermission perm) {
                return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW); // only our Odoo server loads here
            }

            @Override
            public void onMediaPermissionRequest(GeckoSession s, String uri, MediaSource[] video,
                                                 MediaSource[] audio, MediaCallback cb) {
                // Camera for barcode scanning; no microphone.
                if (video != null && video.length > 0) cb.grant(video[video.length - 1].id, null);
                else cb.reject();
            }
        });

        session.setPromptDelegate(new Prompts());
    }

    private void restartSession() {
        ui.post(() -> {
            session.close();
            session = new GeckoSession(new GeckoSessionSettings.Builder().usePrivateMode(false).build());
            setupDelegates();
            session.open(runtime(this));
            view.setSession(session);
            loadPos(false);
        });
    }

    /** Odoo went to its login page or to the back office: show the app's own screens instead. */
    private boolean leftPos(Uri uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (path.startsWith("/web/login")) {
            if (!triedCookieSync) {
                // The app may hold a newer login than the engine: copy it over and retry once.
                triedCookieSync = true;
                ui.post(() -> loadPos(true));
            } else {
                ui.post(() -> openLogin(LoginActivity.STEP_LOGIN));
            }
            return true;
        }
        if (path.equals("/odoo") || path.startsWith("/odoo/") || path.equals("/web") || path.equals("/web/")) {
            ui.post(() -> openLogin(LoginActivity.STEP_POS));
            return true;
        }
        return false;
    }

    private void openExternal(Uri uri) {
        ui.post(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (ActivityNotFoundException ignored) { }
        });
    }

    // ---------- printing ----------

    private void handlePrint(InputStream pdf) {
        if (!new License(this).canPrint()) { // no license after the trial: printing is off
            try { pdf.close(); } catch (Exception ignored) { }
            ui.post(() -> printFailed(License.BLOCKED));
            return;
        }
        final boolean direct = prefs.autoPrint();
        new Thread(() -> {
            try {
                File f = PdfReceipt.save(this, pdf);
                if (!direct) {
                    ui.post(() -> PdfPrintAdapter.print(this, f));
                    return;
                }
                Bitmap img = PdfReceipt.render(f, prefs.paperDots() * ReceiptRenderer.SUPERSAMPLE);
                Printer.get(this).printImage(img, error -> {
                    img.recycle();
                    if (error != null) printFailed(error);
                });
            } catch (Exception e) {
                Log.e(TAG, "print failed", e);
                ui.post(() -> printFailed(String.valueOf(e.getMessage())));
            }
        }).start();
    }

    private void printFailed(String error) {
        if (isFinishing() || LicenseNotice.printingStopped(this, error)) return;
        new AlertDialog.Builder(this)
                .setTitle("Receipt not printed")
                .setMessage(error)
                .setPositiveButton("OK", null)
                .setNeutralButton(License.BLOCKED.equals(error) ? "Enter license" : "Printer settings",
                        (d, w) -> startActivity(new Intent(this, License.BLOCKED.equals(error) ? LicenseActivity.class : SettingsActivity.class)))
                .show();
    }

    // ---------- downloads ----------

    private void saveDownload(WebResponse response) {
        new Thread(() -> {
            String name = fileName(response);
            try {
                InputStream in = response.body;
                if (in == null) throw new IllegalStateException("empty download");
                OutputStream out;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    out = getContentResolver().openOutputStream(u);
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    out = new FileOutputStream(new File(dir, name));
                }
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close();
                in.close();
                ui.post(() -> Toast.makeText(this, "Saved to Downloads: " + name, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "Download failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    static String fileName(WebResponse r) {
        String cd = r.headers.get("Content-Disposition");
        if (cd == null) cd = r.headers.get("content-disposition");
        if (cd != null) {
            int i = cd.indexOf("filename=");
            if (i >= 0) {
                String n = cd.substring(i + 9).split(";")[0].replace("\"", "").trim();
                if (!n.isEmpty()) return n;
            }
        }
        String last = Uri.parse(r.uri).getLastPathSegment();
        return last == null || last.isEmpty() ? "download" : last;
    }

    // ---------- menu ----------

    private void showMenu() {
        // "Offline & sync" is only in the offline edition; the rest keep their numbers below.
        String[] items = Ui.OFFLINE_EDITION
                ? new String[] {"Printer settings", "Switch point of sale", "Open cash drawer", "Offline & sync", "Reload", "Log out", "Exit"}
                : new String[] {"Printer settings", "Switch point of sale", "Open cash drawer", "Reload", "Log out", "Exit"};
        String name = prefs.configName();
        new AlertDialog.Builder(this)
                .setTitle(name.isEmpty() ? "DoniaLink POS" : name)
                .setItems(items, (d, w) -> {
                    int which = !Ui.OFFLINE_EDITION && w >= 3 ? w + 1 : w;
                    if (which == 0) startActivity(new Intent(this, SettingsActivity.class));
                    else if (which == 1) openLogin(LoginActivity.STEP_POS);
                    else if (which == 2) Printer.get(this).openDrawer(error -> { if (error != null) printFailed(error); });
                    else if (which == 3) openOfflinePanel();
                    else if (which == 4) session.reload();
                    else if (which == 5) logout();
                    else finish();
                })
                .show();
    }

    /** The panel of the donialink_pos_offline Odoo module, opened through the bridge extension. */
    private void openOfflinePanel() {
        JSONObject m = new JSONObject();
        try {
            m.put("cmd", "pageEvent");
            m.put("name", "donialink:open");
        } catch (Exception ignored) { }
        sendExt(m).accept(ok -> { }, e -> ui.post(() -> Ui.offlineModuleMissing(this)));
    }

    private void logout() {
        final String server = prefs.server();
        new Thread(() -> new OdooApi(server).logout()).start();
        CookieManager.getInstance().removeAllCookies(null);
        runtime(this).getStorageController().clearData(StorageController.ClearFlags.COOKIES);
        prefs.edit().putInt("configId", 0).putString("posUrl", "").apply();
        session.loadUri("about:blank");
        loadedUrl = "";
        openLogin(LoginActivity.STEP_LOGIN);
    }

    // ---------- page dialogs (alert, confirm, select lists, files, dates) ----------

    private class Prompts implements PromptDelegate {
        @Override
        public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession s, AlertPrompt p) {
            GeckoResult<PromptResponse> r = new GeckoResult<>();
            new AlertDialog.Builder(GeckoPosActivity.this)
                    .setTitle(p.title).setMessage(p.message)
                    .setPositiveButton("OK", (d, w) -> r.complete(p.dismiss()))
                    .setOnCancelListener(d -> r.complete(p.dismiss()))
                    .show();
            return r;
        }

        @Override
        public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession s, ButtonPrompt p) {
            GeckoResult<PromptResponse> r = new GeckoResult<>();
            new AlertDialog.Builder(GeckoPosActivity.this)
                    .setTitle(p.title).setMessage(p.message)
                    .setPositiveButton("OK", (d, w) -> r.complete(p.confirm(ButtonPrompt.Type.POSITIVE)))
                    .setNegativeButton("Cancel", (d, w) -> r.complete(p.confirm(ButtonPrompt.Type.NEGATIVE)))
                    .setOnCancelListener(d -> r.complete(p.dismiss()))
                    .show();
            return r;
        }

        @Override
        public GeckoResult<PromptResponse> onTextPrompt(GeckoSession s, TextPrompt p) {
            GeckoResult<PromptResponse> r = new GeckoResult<>();
            EditText input = new EditText(GeckoPosActivity.this);
            input.setText(p.defaultValue);
            new AlertDialog.Builder(GeckoPosActivity.this)
                    .setTitle(p.title).setMessage(p.message).setView(input)
                    .setPositiveButton("OK", (d, w) -> r.complete(p.confirm(input.getText().toString())))
                    .setNegativeButton("Cancel", (d, w) -> r.complete(p.dismiss()))
                    .setOnCancelListener(d -> r.complete(p.dismiss()))
                    .show();
            return r;
        }

        @Override
        public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession s, BeforeUnloadPrompt p) {
            return GeckoResult.fromValue(p.confirm(AllowOrDeny.ALLOW));
        }

        @Override
        public GeckoResult<PromptResponse> onRepostConfirmPrompt(GeckoSession s, RepostConfirmPrompt p) {
            return GeckoResult.fromValue(p.confirm(AllowOrDeny.ALLOW));
        }

        @Override
        public GeckoResult<PromptResponse> onPopupPrompt(GeckoSession s, PopupPrompt p) {
            return GeckoResult.fromValue(p.confirm(AllowOrDeny.ALLOW));
        }

        /** HTML select lists and menus. */
        @Override
        public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession s, ChoicePrompt p) {
            GeckoResult<PromptResponse> r = new GeckoResult<>();
            final boolean[] answered = {false};
            final List<ChoicePrompt.Choice> flat = new ArrayList<>();
            flatten(p.choices, flat);
            String[] labels = new String[flat.size()];
            boolean[] checked = new boolean[flat.size()];
            for (int i = 0; i < labels.length; i++) {
                labels[i] = flat.get(i).label;
                checked[i] = flat.get(i).selected;
            }
            AlertDialog.Builder b = new AlertDialog.Builder(GeckoPosActivity.this).setTitle(p.title);
            if (p.type == ChoicePrompt.Type.MULTIPLE) {
                b.setMultiChoiceItems(labels, checked, (d, i, on) -> checked[i] = on)
                        .setPositiveButton("OK", (d, w) -> {
                            answered[0] = true;
                            List<String> ids = new ArrayList<>();
                            for (int i = 0; i < checked.length; i++) if (checked[i]) ids.add(flat.get(i).id);
                            r.complete(p.confirm(ids.toArray(new String[0])));
                        });
            } else {
                int sel = -1;
                for (int i = 0; i < checked.length; i++) if (checked[i]) sel = i;
                b.setSingleChoiceItems(labels, sel, (d, i) -> {
                    d.dismiss();
                    if (!answered[0]) { answered[0] = true; r.complete(p.confirm(flat.get(i))); }
                });
            }
            b.setOnCancelListener(d -> { if (!answered[0]) { answered[0] = true; r.complete(p.dismiss()); } });
            b.show();
            return r;
        }

        private void flatten(ChoicePrompt.Choice[] in, List<ChoicePrompt.Choice> out) {
            if (in == null) return;
            for (ChoicePrompt.Choice c : in) {
                if (c.items != null) flatten(c.items, out);
                else if (!c.separator && !c.disabled) out.add(c);
            }
        }

        @Override
        public GeckoResult<PromptResponse> onFilePrompt(GeckoSession s, FilePrompt p) {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE);
            String[] mimes = p.mimeTypes;
            i.setType(mimes != null && mimes.length == 1 && mimes[0].contains("/") ? mimes[0] : "*/*");
            if (p.type == FilePrompt.Type.MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            filePrompt = p;
            fileResult = new GeckoResult<>();
            try {
                startActivityForResult(Intent.createChooser(i, "Choose file"), REQ_FILE);
            } catch (ActivityNotFoundException e) {
                fileResult.complete(p.dismiss());
            }
            return fileResult;
        }

        @Override
        public GeckoResult<PromptResponse> onDateTimePrompt(GeckoSession s, DateTimePrompt p) {
            GeckoResult<PromptResponse> r = new GeckoResult<>();
            java.util.Calendar c = java.util.Calendar.getInstance();
            if (p.type == DateTimePrompt.Type.TIME) {
                TimePickerDialog d = new TimePickerDialog(GeckoPosActivity.this,
                        (v, h, m) -> r.complete(p.confirm(String.format(Locale.US, "%02d:%02d", h, m))),
                        c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true);
                d.setOnCancelListener(x -> r.complete(p.dismiss()));
                d.show();
            } else {
                DatePickerDialog d = new DatePickerDialog(GeckoPosActivity.this,
                        (v, y, mo, day) -> {
                            String date = String.format(Locale.US, "%04d-%02d-%02d", y, mo + 1, day);
                            if (p.type == DateTimePrompt.Type.MONTH) date = date.substring(0, 7);
                            if (p.type == DateTimePrompt.Type.DATETIME_LOCAL) date += "T00:00";
                            r.complete(p.confirm(date));
                        },
                        c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH));
                d.setOnCancelListener(x -> r.complete(p.dismiss()));
                d.show();
            }
            return r;
        }
    }
}
