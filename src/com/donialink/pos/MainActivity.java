package com.donialink.pos;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    static final int REQ_FILE = 10, REQ_CAMERA = 11, REQ_LOGIN = 12;

    /**
     * Replaces window.print. Odoo 18 calls window.print(receiptElement) from printWeb().
     * We copy the receipt HTML plus the page's stylesheets right away (Odoo empties the
     * container after the call) and hand them to the app, which draws them itself.
     * Anything that isn't a POS receipt goes to the normal Android print dialog.
     * Plain ES5 on purpose: it must run on old WebViews too.
     */
    static final String PRINT_HOOK =
            "(function () {\n" +
            "  if (window.__dlPatched) return; window.__dlPatched = true;\n" +
            "  function receipt(arg) {\n" +
            "    if (arg && arg.nodeType === 1) return arg;\n" +
            "    return document.querySelector('.render-container .pos-receipt')\n" +
            "        || document.querySelector('.pos-receipt-print')\n" +
            "        || document.querySelector('.pos-receipt');\n" +
            "  }\n" +
            "  window.print = function (arg) {\n" +
            "    try {\n" +
            "      var el = receipt(arg);\n" +
            "      if (!el || !DoniaPrinter.direct()) { DoniaPrinter.systemPrint(); return; }\n" +
            "      var copy = el.cloneNode(true);\n" +
            "      copy.className += ' pos-receipt-print';\n" +
            "      var css = Array.prototype.map.call(document.querySelectorAll('link[rel=\"stylesheet\"], style'),\n" +
            "        function (n) { var c = n.cloneNode(true); if (n.href) c.setAttribute('href', n.href); return c.outerHTML; }).join(' ');\n" +
            "      DoniaPrinter.printHtml(document.baseURI, document.documentElement.className, css, copy.outerHTML);\n" +
            "    } catch (e) { DoniaPrinter.log(String(e)); DoniaPrinter.systemPrint(); }\n" +
            "  };\n" +
            "})();";

    /** Opens the offline module's panel; false when the module isn't installed on the server. */
    static final String OFFLINE_OPEN =
            "(function () {\n" +
            "  if (!document.documentElement.hasAttribute('data-dl-offline')) return false;\n" +
            "  window.dispatchEvent(new Event('donialink:open'));\n" +
            "  return true;\n" +
            "})();";

    private WebView web;
    private ReceiptRenderer renderer;
    private Prefs prefs;
    private String loadedUrl = "";
    private boolean loginOpen;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingPermission;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (new Prefs(this).useGecko(this)) {
            startActivity(new Intent(this, GeckoPosActivity.class));
            finish();
            return;
        }
        WebView.enableSlowWholeDocumentDraw(); // lets the receipt renderer draw the whole receipt
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.NAVY);
        prefs = new Prefs(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        root.addView(Ui.gearButton(this, new Runnable() {
            @Override public void run() { showMenu(); }
        }));
        setContentView(root);
        renderer = new ReceiptRenderer(this, root);
        setupWebView();

        if (state != null) web.restoreState(state);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web == null) return; // handed over to GeckoPosActivity
        web.onResume();
        new License(this).checkOnStart(what -> LicenseNotice.show(this, what));
        if (loginOpen) return;
        String start = prefs.startUrl();
        if (start.isEmpty()) {
            openLogin(prefs.server().isEmpty() ? LoginActivity.STEP_SERVER : LoginActivity.STEP_POS);
        } else if (!start.equals(loadedUrl)) {
            loadPos();
        }
    }

    private void loadPos() {
        loadedUrl = prefs.startUrl();
        web.loadUrl(loadedUrl);
    }

    private void openLogin(String step) {
        if (loginOpen) return;
        loginOpen = true;
        startActivityForResult(new Intent(this, LoginActivity.class).putExtra(LoginActivity.EXTRA_STEP, step), REQ_LOGIN);
    }

    @Override
    protected void onPause() {
        if (web == null) { super.onPause(); return; }
        web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    // ---------- WebView ----------

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "DoniaPrinter");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return openOutside(req.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return openOutside(Uri.parse(url));
            }

            @Override
            public void onPageStarted(WebView v, String url, Bitmap icon) {
                leftPos(Uri.parse(url)); // catches server redirects too
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                v.evaluateJavascript(PRINT_HOOK, null);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                int c = err.getErrorCode(); // network failures only, not loads we stopped ourselves
                boolean network = c == ERROR_HOST_LOOKUP || c == ERROR_CONNECT || c == ERROR_TIMEOUT || c == ERROR_IO;
                if (req.isForMainFrame() && network) Ui.serverUnreachable(MainActivity.this, String.valueOf(err.getDescription()), new Runnable() {
                    @Override public void run() { loadPos(); }
                });
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int progress) {
                if (progress == 100) v.evaluateJavascript(PRINT_HOOK, null);
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest req) {
                runOnUiThread(new Runnable() {
                    @Override public void run() { handlePermission(req); }
                });
            }
        });

        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String disposition, String mime, long len) {
                download(url, ua, disposition, mime);
            }
        });
    }

    /** Stays on the Odoo server; other sites open in the browser. */
    private boolean openOutside(Uri uri) {
        Uri home = Uri.parse(prefs.server());
        String scheme = uri.getScheme();
        if (("http".equals(scheme) || "https".equals(scheme))
                && uri.getHost() != null && uri.getHost().equalsIgnoreCase(home.getHost())) {
            return leftPos(uri);
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) { }
        return true;
    }

    /**
     * Odoo went to its login page (session expired) or to the back office (e.g. after closing
     * the register): show our own login / POS list instead.
     */
    private boolean leftPos(Uri uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (path.startsWith("/web/login")) {
            web.stopLoading();
            openLogin(LoginActivity.STEP_LOGIN);
            return true;
        }
        if (path.equals("/odoo") || path.startsWith("/odoo/") || path.equals("/web") || path.equals("/web/")) {
            web.stopLoading();
            openLogin(LoginActivity.STEP_POS);
            return true;
        }
        return false;
    }

    private void handlePermission(PermissionRequest req) {
        boolean wantsCamera = false;
        for (String r : req.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) wantsCamera = true;
        }
        if (!wantsCamera) { req.deny(); return; }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingPermission = req;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        req.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_CAMERA && pendingPermission != null) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                pendingPermission.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            } else {
                pendingPermission.deny();
            }
            pendingPermission = null;
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == REQ_LOGIN) {
            loginOpen = false;
            if (result == RESULT_OK) loadPos();
            else if (prefs.startUrl().isEmpty()) finish(); // backed out without choosing a POS
            else if (web.getUrl() == null || leftPosUrl(web.getUrl())) loadPos();
            return;
        }
        if (code == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCallback = null;
            return;
        }
        super.onActivityResult(code, result, data);
    }

    static boolean leftPosUrl(String url) {
        String path = Uri.parse(url).getPath();
        return path == null || !path.startsWith("/pos/");
    }

    private void download(String url, String ua, String disposition, String mime) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            toast("This file can't be downloaded from the app");
            return;
        }
        try {
            String name = URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setMimeType(mime);
            r.addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url));
            r.addRequestHeader("User-Agent", ua);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
            toast("Downloading " + name);
        } catch (Exception e) {
            toast("Download failed: " + e.getMessage());
        }
    }

    // ---------- Printing ----------

    /** Called from the page's JavaScript (on a background thread). */
    class Bridge {
        @JavascriptInterface
        public boolean direct() {
            return prefs.autoPrint();
        }

        @JavascriptInterface
        public void printHtml(final String base, final String htmlClass, final String css, final String receipt) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (!new License(MainActivity.this).canPrint()) { printFailed(License.BLOCKED); return; }
                    renderer.render(base, htmlClass, css, receipt, prefs.paperDots(), new ReceiptRenderer.Done() {
                        @Override public void done(final Bitmap img, String error) {
                            if (img == null) { printFailed(error); return; }
                            Printer.get(MainActivity.this).printImage(img, new Printer.Callback() {
                                @Override public void done(String err) {
                                    img.recycle();
                                    if (err != null) printFailed(err);
                                }
                            });
                        }
                    });
                }
            });
        }

        @JavascriptInterface
        public void systemPrint() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (!new License(MainActivity.this).canPrint()) { printFailed(License.BLOCKED); return; }
                    MainActivity.this.systemPrint();
                }
            });
        }

        @JavascriptInterface
        public void log(String msg) {
            Log.w(Printer.TAG, "page: " + msg);
        }
    }

    private void printFailed(String error) {
        if (LicenseNotice.printingStopped(this, error)) return;
        final boolean trialOver = License.BLOCKED.equals(error);
        new AlertDialog.Builder(this)
                .setTitle("Receipt not printed")
                .setMessage(error)
                .setPositiveButton("OK", null)
                .setNeutralButton(trialOver ? "Enter license" : "Printer settings", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (trialOver) startActivity(new Intent(MainActivity.this, LicenseActivity.class));
                        else openSettings();
                    }
                })
                .show();
    }

    private void systemPrint() {
        PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
        if (pm == null) return;
        String name = "DoniaLink POS";
        pm.print(name, web.createPrintDocumentAdapter(name), new PrintAttributes.Builder().build());
    }

    // ---------- Menu / settings button ----------

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) { web.goBack(); return; }
        showMenu();
    }

    private void showMenu() {
        // "Offline & sync" is only in the offline edition; the rest keep their numbers below.
        String[] items = Ui.OFFLINE_EDITION
                ? new String[] {"Printer settings", "Switch point of sale", "Open cash drawer", "Offline & sync", "Reload", "Log out", "Exit"}
                : new String[] {"Printer settings", "Switch point of sale", "Open cash drawer", "Reload", "Log out", "Exit"};
        String name = prefs.configName();
        new AlertDialog.Builder(this)
                .setTitle(name.isEmpty() ? "DoniaLink POS" : name)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (!Ui.OFFLINE_EDITION && which >= 3) which++;
                        if (which == 0) openSettings();
                        else if (which == 1) openLogin(LoginActivity.STEP_POS);
                        else if (which == 2) Printer.get(MainActivity.this).openDrawer(new Printer.Callback() {
                            @Override public void done(String error) { if (error != null) printFailed(error); }
                        });
                        else if (which == 3) openOfflinePanel();
                        else if (which == 4) web.reload();
                        else if (which == 5) logout();
                        else finish();
                    }
                })
                .show();
    }

    /** The panel of the donialink_pos_offline Odoo module (server status, sync, refresh data). */
    private void openOfflinePanel() {
        web.evaluateJavascript(OFFLINE_OPEN, new ValueCallback<String>() {
            @Override public void onReceiveValue(String ok) {
                if (!"true".equals(ok)) Ui.offlineModuleMissing(MainActivity.this);
            }
        });
    }

    private void logout() {
        final String server = prefs.server();
        new Thread(new Runnable() {
            @Override public void run() { new OdooApi(server).logout(); }
        }).start();
        CookieManager.getInstance().removeAllCookies(null);
        prefs.edit().putInt("configId", 0).putString("posUrl", "").apply();
        web.loadUrl("about:blank");
        loadedUrl = "";
        openLogin(LoginActivity.STEP_LOGIN);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
